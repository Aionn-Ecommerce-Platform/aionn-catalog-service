package com.aionn.catalog.infrastructure.search;

import com.aionn.catalog.infrastructure.config.properties.CatalogSearchProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.ErrorResponse;
import org.opensearch.client.opensearch._types.OpenSearchException;
import org.opensearch.client.opensearch.core.CountRequest;
import org.opensearch.client.opensearch.core.CountResponse;
import org.opensearch.client.opensearch.indices.CreateIndexRequest;
import org.opensearch.client.opensearch.indices.DeleteIndexRequest;
import org.opensearch.client.opensearch.indices.ExistsAliasRequest;
import org.opensearch.client.opensearch.indices.ExistsRequest;
import org.opensearch.client.opensearch.indices.GetAliasRequest;
import org.opensearch.client.opensearch.indices.GetAliasResponse;
import org.opensearch.client.opensearch.indices.OpenSearchIndicesClient;
import org.opensearch.client.opensearch.indices.RefreshRequest;
import org.opensearch.client.opensearch.indices.RefreshResponse;
import org.opensearch.client.opensearch.indices.UpdateAliasesRequest;
import org.opensearch.client.opensearch.indices.get_alias.IndexAliases;
import org.opensearch.client.transport.endpoints.BooleanResponse;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OpenSearchIndexInitializerTest {

    private OpenSearchClient client;
    private OpenSearchIndicesClient indices;
    private OpenSearchIndexInitializer initializer;
    private static final java.time.Clock FIXED_CLOCK =
            java.time.Clock.fixed(java.time.Instant.parse("2026-01-01T00:00:00Z"), java.time.ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        client = mock(OpenSearchClient.class);
        indices = mock(OpenSearchIndicesClient.class);
        when(client.indices()).thenReturn(indices);
        CatalogSearchProperties props = new CatalogSearchProperties("opensearch",
                new CatalogSearchProperties.OpenSearch("localhost", 9200, "http", "catalog-products", "", "",
                        Duration.ofSeconds(3), Duration.ofSeconds(10), 1, 0, 2, 15, 50, 100, 50));
        initializer = new OpenSearchIndexInitializer(client, props, FIXED_CLOCK);
    }

    private static OpenSearchException unavailable() {
        return new OpenSearchException(new ErrorResponse.Builder()
                .status(500)
                .error(e -> e.type("boom").reason("down"))
                .build());
    }

    private void stubCount(long count) throws Exception {
        RefreshResponse refreshResponse = mock(RefreshResponse.class);
        when(indices.refresh(any(RefreshRequest.class))).thenReturn(refreshResponse);
        CountResponse countResponse = mock(CountResponse.class);
        when(countResponse.count()).thenReturn(count);
        when(client.count(any(CountRequest.class))).thenReturn(countResponse);
    }

    @Test
    void skipsCreationWhenAliasExists() throws Exception {
        when(indices.existsAlias(any(ExistsAliasRequest.class))).thenReturn(new BooleanResponse(true));

        initializer.ensureIndexExists();

        verify(indices, never()).create(any(CreateIndexRequest.class));
        verify(indices, never()).updateAliases(any(UpdateAliasesRequest.class));
    }

    @Test
    void skipsCreationWhenConcreteIndexExists() throws Exception {
        when(indices.existsAlias(any(ExistsAliasRequest.class))).thenReturn(new BooleanResponse(false));
        when(indices.exists(any(ExistsRequest.class))).thenReturn(new BooleanResponse(true));

        initializer.ensureIndexExists();

        verify(indices, never()).create(any(CreateIndexRequest.class));
        verify(indices, never()).updateAliases(any(UpdateAliasesRequest.class));
    }

    @Test
    void createsPhysicalIndexAndAliasWhenMissing() throws Exception {
        when(indices.existsAlias(any(ExistsAliasRequest.class))).thenReturn(new BooleanResponse(false));
        when(indices.exists(any(ExistsRequest.class))).thenReturn(new BooleanResponse(false));

        initializer.ensureIndexExists();

        verify(indices).create(any(CreateIndexRequest.class));
        verify(indices).updateAliases(any(UpdateAliasesRequest.class));
    }

    @Test
    void swallowsClientErrors() throws Exception {
        when(indices.existsAlias(any(ExistsAliasRequest.class))).thenThrow(unavailable());

        initializer.ensureIndexExists();

        verify(indices, never()).create(any(CreateIndexRequest.class));
    }

    @Test
    void prepareRebuildCreatesStagingIndexWithoutTouchingLiveAlias() throws Exception {
        when(indices.existsAlias(any(ExistsAliasRequest.class))).thenReturn(new BooleanResponse(true));
        GetAliasResponse aliasResponse = mock(GetAliasResponse.class);
        when(aliasResponse.result()).thenReturn(Map.of("catalog-products-old", mock(IndexAliases.class)));
        when(indices.getAlias(any(GetAliasRequest.class))).thenReturn(aliasResponse);

        OpenSearchIndexInitializer.RebuildPlan plan = initializer.prepareRebuild();

        assertThat(plan).isNotNull();
        assertThat(plan.aliasName()).isEqualTo("catalog-products");
        assertThat(plan.stagingIndex()).startsWith("catalog-products-").isNotEqualTo("catalog-products");
        assertThat(plan.hadAlias()).isTrue();
        assertThat(plan.previousIndexes()).containsExactly("catalog-products-old");
        verify(indices).create(any(CreateIndexRequest.class));
        verify(indices, never()).delete(any(DeleteIndexRequest.class));
        verify(indices, never()).updateAliases(any(UpdateAliasesRequest.class));
    }

    @Test
    void prepareRebuildRecordsLegacyConcreteIndexAsPrevious() throws Exception {
        when(indices.existsAlias(any(ExistsAliasRequest.class))).thenReturn(new BooleanResponse(false));
        when(indices.exists(any(ExistsRequest.class))).thenReturn(new BooleanResponse(true));

        OpenSearchIndexInitializer.RebuildPlan plan = initializer.prepareRebuild();

        assertThat(plan).isNotNull();
        assertThat(plan.hadAlias()).isFalse();
        assertThat(plan.previousIndexes()).containsExactly("catalog-products");
        verify(indices).create(any(CreateIndexRequest.class));
        verify(indices, never()).delete(any(DeleteIndexRequest.class));
        verify(indices, never()).getAlias(any(GetAliasRequest.class));
    }

    @Test
    void prepareRebuildFreshClusterHasNoPreviousIndexes() throws Exception {
        when(indices.existsAlias(any(ExistsAliasRequest.class))).thenReturn(new BooleanResponse(false));
        when(indices.exists(any(ExistsRequest.class))).thenReturn(new BooleanResponse(false));

        OpenSearchIndexInitializer.RebuildPlan plan = initializer.prepareRebuild();

        assertThat(plan).isNotNull();
        assertThat(plan.hadAlias()).isFalse();
        assertThat(plan.previousIndexes()).isEmpty();
        verify(indices).create(any(CreateIndexRequest.class));
    }

    @Test
    void prepareRebuildReturnsNullWhenStagingCreationFails() throws Exception {
        when(indices.existsAlias(any(ExistsAliasRequest.class))).thenReturn(new BooleanResponse(false));
        when(indices.exists(any(ExistsRequest.class))).thenReturn(new BooleanResponse(true));
        when(indices.create(any(CreateIndexRequest.class))).thenThrow(unavailable());

        OpenSearchIndexInitializer.RebuildPlan plan = initializer.prepareRebuild();

        assertThat(plan).isNull();
        verify(indices, never()).delete(any(DeleteIndexRequest.class));
        verify(indices, never()).updateAliases(any(UpdateAliasesRequest.class));
    }

    @Test
    void activateRebuildSwapsAliasAndDeletesOldIndexWhenVerified() throws Exception {
        stubCount(5L);
        OpenSearchIndexInitializer.RebuildPlan plan = new OpenSearchIndexInitializer.RebuildPlan(
                "catalog-products", "catalog-products-new", List.of("catalog-products-old"), true);

        boolean activated = initializer.activateRebuild(plan, 5L);

        assertThat(activated).isTrue();
        verify(indices).refresh(any(RefreshRequest.class));
        verify(indices).updateAliases(any(UpdateAliasesRequest.class));
        verify(indices).delete(any(DeleteIndexRequest.class));
    }

    @Test
    void activateRebuildKeepsPreviousIndexWhenDocumentCountMismatches() throws Exception {
        stubCount(3L);
        OpenSearchIndexInitializer.RebuildPlan plan = new OpenSearchIndexInitializer.RebuildPlan(
                "catalog-products", "catalog-products-new", List.of("catalog-products-old"), true);

        boolean activated = initializer.activateRebuild(plan, 5L);

        assertThat(activated).isFalse();
        verify(indices).refresh(any(RefreshRequest.class));
        verify(indices, never()).updateAliases(any(UpdateAliasesRequest.class));
        verify(indices, never()).delete(any(DeleteIndexRequest.class));
    }

    @Test
    void activateRebuildMigratesLegacyConcreteIndex() throws Exception {
        stubCount(2L);
        OpenSearchIndexInitializer.RebuildPlan plan = new OpenSearchIndexInitializer.RebuildPlan(
                "catalog-products", "catalog-products-new", List.of("catalog-products"), false);

        boolean activated = initializer.activateRebuild(plan, 2L);

        assertThat(activated).isTrue();
        verify(indices).delete(any(DeleteIndexRequest.class));
        verify(indices).updateAliases(any(UpdateAliasesRequest.class));
    }

    @Test
    void activateRebuildFreshClusterAddsAliasOnly() throws Exception {
        stubCount(0L);
        OpenSearchIndexInitializer.RebuildPlan plan = new OpenSearchIndexInitializer.RebuildPlan(
                "catalog-products", "catalog-products-new", List.of(), false);

        boolean activated = initializer.activateRebuild(plan, 0L);

        assertThat(activated).isTrue();
        verify(indices).updateAliases(any(UpdateAliasesRequest.class));
        verify(indices, never()).delete(any(DeleteIndexRequest.class));
    }

    @Test
    void abortRebuildDeletesOnlyStagingIndex() throws Exception {
        OpenSearchIndexInitializer.RebuildPlan plan = new OpenSearchIndexInitializer.RebuildPlan(
                "catalog-products", "catalog-products-new", List.of("catalog-products-old"), true);

        initializer.abortRebuild(plan);

        verify(indices).delete(any(DeleteIndexRequest.class));
        verify(indices, never()).updateAliases(any(UpdateAliasesRequest.class));
    }
}
