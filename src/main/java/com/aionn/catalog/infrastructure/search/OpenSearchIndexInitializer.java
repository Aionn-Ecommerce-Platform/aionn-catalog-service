package com.aionn.catalog.infrastructure.search;

import org.opensearch.client.opensearch._types.mapping.DynamicMapping;

import com.aionn.catalog.infrastructure.config.properties.CatalogSearchProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.analysis.Analyzer;
import org.opensearch.client.opensearch._types.analysis.CustomAnalyzer;
import org.opensearch.client.opensearch._types.analysis.EdgeNGramTokenFilter;
import org.opensearch.client.opensearch._types.analysis.TokenFilter;
import org.opensearch.client.opensearch._types.analysis.TokenFilterDefinition;
import org.opensearch.client.opensearch._types.mapping.DateProperty;
import org.opensearch.client.opensearch._types.mapping.DoubleNumberProperty;
import org.opensearch.client.opensearch._types.mapping.KeywordProperty;
import org.opensearch.client.opensearch._types.mapping.LongNumberProperty;
import org.opensearch.client.opensearch._types.mapping.ObjectProperty;
import org.opensearch.client.opensearch._types.mapping.Property;
import org.opensearch.client.opensearch._types.mapping.TextProperty;
import org.opensearch.client.opensearch._types.mapping.TypeMapping;
import org.opensearch.client.opensearch.core.CountRequest;
import org.opensearch.client.opensearch.indices.CreateIndexRequest;
import org.opensearch.client.opensearch.indices.DeleteIndexRequest;
import org.opensearch.client.opensearch.indices.ExistsAliasRequest;
import org.opensearch.client.opensearch.indices.ExistsRequest;
import org.opensearch.client.opensearch.indices.GetAliasRequest;
import org.opensearch.client.opensearch.indices.GetAliasResponse;
import org.opensearch.client.opensearch.indices.IndexSettings;
import org.opensearch.client.opensearch.indices.IndexSettingsAnalysis;
import org.opensearch.client.opensearch.indices.RefreshRequest;
import org.opensearch.client.opensearch.indices.UpdateAliasesRequest;
import org.opensearch.client.opensearch.indices.update_aliases.Action;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "catalog.search", name = "provider", havingValue = "opensearch")
public class OpenSearchIndexInitializer {

        private static final String ANALYZER_TEXT = "aionn_text";
        private static final String ANALYZER_AUTOCOMPLETE = "aionn_autocomplete";

        private final OpenSearchClient client;
        private final CatalogSearchProperties searchProperties;
        private final Clock clock;

        public record RebuildPlan(
                        String aliasName,
                        String stagingIndex,
                        List<String> previousIndexes,
                        boolean hadAlias) {

                public RebuildPlan {
                        previousIndexes = List.copyOf(previousIndexes);
                }
        }

        public void ensureIndexExists() {
                String indexName = searchProperties.opensearch().indexName();
                try {
                        if (existsAlias(indexName) || indexExists(indexName)) {
                                log.info("OpenSearch index '{}' already exists", indexName);
                                return;
                        }
                        String physicalIndex = nextStagingIndex(indexName);
                        createIndex(physicalIndex);
                        addAlias(physicalIndex, indexName);
                        log.info("OpenSearch index '{}' created as '{}' with custom mappings", indexName,
                                        physicalIndex);
                } catch (IOException ex) {
                        log.error("Failed to ensure OpenSearch index '{}' exists; search may be degraded", indexName,
                                        ex);
                } catch (RuntimeException ex) {
                        log.error("Unexpected error while ensuring OpenSearch index '{}'", indexName, ex);
                }
        }

        /**
         * Builds a separate physical index for a clean rebuild. The live index/alias is
         * left untouched until {@link #activateRebuild(RebuildPlan, long)} verifies that
         * the rebuilt index contains all expected documents.
         */
        public RebuildPlan prepareRebuild() {
                String indexName = searchProperties.opensearch().indexName();
                try {
                        boolean aliasExists = existsAlias(indexName);
                        List<String> previousIndexes = new ArrayList<>();
                        if (aliasExists) {
                                GetAliasResponse response = client.indices()
                                                .getAlias(GetAliasRequest.of(req -> req.name(indexName)));
                                if (response != null && response.result() != null) {
                                        previousIndexes.addAll(response.result().keySet());
                                }
                        } else if (indexExists(indexName)) {
                                previousIndexes.add(indexName);
                        }
                        String stagingIndex = nextStagingIndex(indexName);
                        createIndex(stagingIndex);
                        log.info("Prepared staging OpenSearch index '{}' for rebuild of '{}' (previous indexes: {})",
                                        stagingIndex, indexName, previousIndexes);
                        return new RebuildPlan(indexName, stagingIndex, previousIndexes, aliasExists);
                } catch (IOException ex) {
                        log.error("Failed to prepare OpenSearch rebuild for '{}'; keeping live index unchanged",
                                        indexName, ex);
                        return null;
                } catch (RuntimeException ex) {
                        log.error("Unexpected error while preparing OpenSearch rebuild for '{}'", indexName, ex);
                        return null;
                }
        }

        /**
         * Verifies the staged index document count and atomically switches reads/writes
         * to it. Returns false (leaving the previous index/alias untouched) when
         * verification fails.
         */
        public boolean activateRebuild(RebuildPlan plan, long expectedDocuments) {
                try {
                        client.indices()
                                        .refresh(RefreshRequest.of(req -> req.index(plan.stagingIndex())));
                        long actualDocuments = client.count(
                                        CountRequest.of(req -> req.index(plan.stagingIndex()))).count();
                        if (actualDocuments != expectedDocuments) {
                                log.error("Rebuild verification failed for '{}': expected {} documents but staged index '{}' has {}; keeping previous index",
                                                plan.aliasName(), expectedDocuments, plan.stagingIndex(),
                                                actualDocuments);
                                return false;
                        }

                        if (plan.hadAlias() && !plan.previousIndexes().isEmpty()) {
                                List<Action> actions = new ArrayList<>();
                                actions.add(addAliasAction(plan.stagingIndex(), plan.aliasName()));
                                for (String previous : plan.previousIndexes()) {
                                        if (!previous.equals(plan.stagingIndex())) {
                                                actions.add(removeAliasAction(previous, plan.aliasName()));
                                        }
                                }
                                client.indices().updateAliases(
                                                UpdateAliasesRequest.of(req -> req.actions(actions)));
                                for (String previous : plan.previousIndexes()) {
                                        if (!previous.equals(plan.stagingIndex())) {
                                                deleteIndexQuietly(previous);
                                        }
                                }
                        } else {
                                // Either a fresh cluster or a legacy concrete index with the configured name.
                                for (String previous : plan.previousIndexes()) {
                                        if (!previous.equals(plan.stagingIndex())) {
                                                deleteIndexQuietly(previous);
                                        }
                                }
                                addAlias(plan.stagingIndex(), plan.aliasName());
                        }
                        log.info("Activated rebuilt OpenSearch index '{}' for '{}' with {} documents",
                                        plan.stagingIndex(), plan.aliasName(), actualDocuments);
                        return true;
                } catch (IOException ex) {
                        log.error("Failed to activate rebuilt OpenSearch index '{}'; keeping previous index",
                                        plan.stagingIndex(), ex);
                        return false;
                } catch (RuntimeException ex) {
                        log.error("Unexpected error while activating rebuilt OpenSearch index '{}'",
                                        plan.stagingIndex(), ex);
                        return false;
                }
        }

        public void abortRebuild(RebuildPlan plan) {
                if (plan == null || plan.stagingIndex() == null) {
                        return;
                }
                try {
                        client.indices().delete(DeleteIndexRequest.of(req -> req.index(plan.stagingIndex())));
                        log.info("Removed staging OpenSearch index '{}'; previous index kept", plan.stagingIndex());
                } catch (IOException ex) {
                        log.warn("Failed to remove staging OpenSearch index '{}': {}", plan.stagingIndex(),
                                        ex.getMessage());
                } catch (RuntimeException ex) {
                        log.warn("Unexpected error while removing staging OpenSearch index '{}'",
                                        plan.stagingIndex(), ex);
                }
        }

        private boolean existsAlias(String indexName) throws IOException {
                return client.indices()
                                .existsAlias(ExistsAliasRequest.of(req -> req.name(indexName)))
                                .value();
        }

        private boolean indexExists(String indexName) throws IOException {
                return client.indices()
                                .exists(ExistsRequest.of(req -> req.index(indexName)))
                                .value();
        }

        private String nextStagingIndex(String indexName) {
                return indexName + "-" + Long.toString(clock.millis(), 36);
        }

        private void addAlias(String physicalIndex, String aliasName) throws IOException {
                client.indices().updateAliases(UpdateAliasesRequest.of(req -> req
                                .actions(addAliasAction(physicalIndex, aliasName))));
        }

        private static Action addAliasAction(String physicalIndex, String aliasName) {
                return Action.of(action -> action.add(add -> add
                                .index(physicalIndex)
                                .alias(aliasName)));
        }

        private static Action removeAliasAction(String physicalIndex, String aliasName) {
                return Action.of(action -> action.remove(remove -> remove
                                .index(physicalIndex)
                                .alias(aliasName)));
        }

        private void deleteIndexQuietly(String indexName) {
                try {
                        client.indices().delete(DeleteIndexRequest.of(req -> req.index(indexName)));
                } catch (IOException | RuntimeException ex) {
                        log.warn("Failed to delete old OpenSearch index '{}': {}", indexName, ex.getMessage());
                }
        }

        private void createIndex(String indexName) throws IOException {
                client.indices().create(CreateIndexRequest.of(req -> req
                                .index(indexName)
                                .settings(buildSettings())
                                .mappings(buildMappings())));
        }

        private IndexSettings buildSettings() {
                TokenFilter edgeNgram = new TokenFilter.Builder()
                                .definition(TokenFilterDefinition.of(b -> b
                                                .edgeNgram(EdgeNGramTokenFilter.of(en -> en
                                                        .minGram(searchProperties.opensearch().ngramMin())
                                                        .maxGram(searchProperties.opensearch().ngramMax())))))
                                .build();

                Analyzer textAnalyzer = Analyzer.of(b -> b
                                .custom(CustomAnalyzer.of(c -> c
                                                .tokenizer("standard")
                                                .filter("lowercase", "asciifolding"))));
                Analyzer autocompleteAnalyzer = Analyzer.of(b -> b
                                .custom(CustomAnalyzer.of(c -> c
                                                .tokenizer("standard")
                                                .filter("lowercase", "asciifolding", "aionn_edge_ngram"))));

                IndexSettingsAnalysis analysis = IndexSettingsAnalysis.of(b -> b
                                .filter("aionn_edge_ngram", edgeNgram)
                                .analyzer(ANALYZER_TEXT, textAnalyzer)
                                .analyzer(ANALYZER_AUTOCOMPLETE, autocompleteAnalyzer));

                return IndexSettings.of(b -> b
                                .numberOfShards(String.valueOf(searchProperties.opensearch().indexShards()))
                                .numberOfReplicas(String.valueOf(searchProperties.opensearch().indexReplicas()))
                                .analysis(analysis));
        }

        private TypeMapping buildMappings() {
                Property keyword = Property.of(b -> b.keyword(KeywordProperty.of(k -> k)));
                Property keywordNoIndex = Property.of(b -> b.keyword(KeywordProperty.of(k -> k.index(false))));
                Property doubleP = Property.of(b -> b.double_(DoubleNumberProperty.of(d -> d)));
                Property longP = Property.of(b -> b.long_(LongNumberProperty.of(d -> d)));
                Property dateP = Property.of(b -> b.date(DateProperty.of(d -> d)));
                Property attributesObj = Property.of(b -> b.object(ObjectProperty.of(o -> o
                                .dynamic(DynamicMapping.True))));

                Property nameField = Property.of(b -> b.text(TextProperty.of(t -> t
                                .analyzer(ANALYZER_TEXT)
                                .fields("autocomplete", Property.of(p -> p.text(TextProperty.of(at -> at
                                                .analyzer(ANALYZER_AUTOCOMPLETE)
                                                .searchAnalyzer(ANALYZER_TEXT)))))
                                .fields("raw", keyword))));
                Property descriptionField = Property.of(b -> b.text(TextProperty.of(t -> t.analyzer(ANALYZER_TEXT))));

                return TypeMapping.of(b -> b
                                .properties("productId", keyword)
                                .properties("merchantId", keyword)
                                .properties("name", nameField)
                                .properties("description", descriptionField)
                                .properties("brandId", keyword)
                                .properties("categoryIds", keyword)
                                .properties("collectionIds", keyword)
                                .properties("tags", keyword)
                                .properties("imageList", keywordNoIndex)
                                .properties("filterableAttributes", attributesObj)
                                .properties("priceFrom", doubleP)
                                .properties("priceTo", doubleP)
                                .properties("currency", keyword)
                                .properties("status", keyword)
                                .properties("updatedAt", dateP)
                                .properties("rating", doubleP)
                                .properties("soldCount", longP));
        }
}
