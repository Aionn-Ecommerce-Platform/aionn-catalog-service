package com.aionn.catalog.infrastructure.search;

import com.aionn.catalog.application.service.ProductService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Order(1)
public class CatalogIndexStartupInitializer {

    private final ProductService productService;
    private final ObjectProvider<OpenSearchIndexInitializer> indexInitializer;
    private final SearchIndexTarget searchIndexTarget;

    public CatalogIndexStartupInitializer(
            ProductService productService,
            ObjectProvider<OpenSearchIndexInitializer> indexInitializer,
            SearchIndexTarget searchIndexTarget) {
        this.productService = productService;
        this.indexInitializer = indexInitializer;
        this.searchIndexTarget = searchIndexTarget;
    }

    @Order(1)
    @EventListener(ApplicationReadyEvent.class)
    public void initializeIndex() {
        log.info("Application ready; triggering catalog search index sync...");
        OpenSearchIndexInitializer initializer = indexInitializer.getIfAvailable();
        if (initializer == null) {
            syncExistingIndex();
            return;
        }

        OpenSearchIndexInitializer.RebuildPlan plan = initializer.prepareRebuild();
        if (plan == null) {
            log.warn("Could not prepare staging OpenSearch index; syncing into the existing index without rebuild");
            initializer.ensureIndexExists();
            syncExistingIndex();
            return;
        }

        boolean activated = false;
        searchIndexTarget.useWriteIndex(plan.stagingIndex());
        try {
            long syncedDocuments = productService.syncAllToSearchIndex();
            activated = initializer.activateRebuild(plan, syncedDocuments);
        } catch (RuntimeException ex) {
            log.error("Failed to rebuild catalog search index from published products", ex);
        } finally {
            searchIndexTarget.clearWriteIndex();
            if (!activated) {
                initializer.abortRebuild(plan);
            }
        }
    }

    private void syncExistingIndex() {
        try {
            productService.syncAllToSearchIndex();
        } catch (RuntimeException ex) {
            log.error("Failed to sync catalog products to search index on startup", ex);
        }
    }
}
