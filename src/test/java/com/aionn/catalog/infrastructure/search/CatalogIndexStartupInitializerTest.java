package com.aionn.catalog.infrastructure.search;

import com.aionn.catalog.application.service.ProductService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CatalogIndexStartupInitializerTest {

    @Mock
    private ProductService productService;

    @Mock
    private ObjectProvider<OpenSearchIndexInitializer> indexInitializerProvider;

    @Mock
    private OpenSearchIndexInitializer indexInitializer;

    @Mock
    private SearchIndexTarget searchIndexTarget;

    @InjectMocks
    private CatalogIndexStartupInitializer initializer;

    private static OpenSearchIndexInitializer.RebuildPlan plan() {
        return new OpenSearchIndexInitializer.RebuildPlan(
                "catalog-products", "catalog-products-staging", List.of("catalog-products-old"), true);
    }

    @Test
    void rebuildsIntoStagingIndexAndActivatesAfterVerifiedSync() {
        OpenSearchIndexInitializer.RebuildPlan plan = plan();
        when(indexInitializerProvider.getIfAvailable()).thenReturn(indexInitializer);
        when(indexInitializer.prepareRebuild()).thenReturn(plan);
        when(productService.syncAllToSearchIndex()).thenReturn(4L);
        when(indexInitializer.activateRebuild(plan, 4L)).thenReturn(true);

        initializer.initializeIndex();

        verify(searchIndexTarget).useWriteIndex("catalog-products-staging");
        verify(productService).syncAllToSearchIndex();
        verify(indexInitializer).activateRebuild(plan, 4L);
        verify(searchIndexTarget).clearWriteIndex();
        verify(indexInitializer, never()).abortRebuild(any());
        verify(indexInitializer, never()).ensureIndexExists();
    }

    @Test
    void abortsStagingRebuildWhenSyncThrows() {
        OpenSearchIndexInitializer.RebuildPlan plan = plan();
        when(indexInitializerProvider.getIfAvailable()).thenReturn(indexInitializer);
        when(indexInitializer.prepareRebuild()).thenReturn(plan);
        when(productService.syncAllToSearchIndex()).thenThrow(new RuntimeException("boom"));

        initializer.initializeIndex();

        verify(searchIndexTarget).useWriteIndex("catalog-products-staging");
        verify(searchIndexTarget).clearWriteIndex();
        verify(indexInitializer).abortRebuild(plan);
        verify(indexInitializer, never()).activateRebuild(any(), anyLong());
    }

    @Test
    void abortsStagingRebuildWhenVerificationFails() {
        OpenSearchIndexInitializer.RebuildPlan plan = plan();
        when(indexInitializerProvider.getIfAvailable()).thenReturn(indexInitializer);
        when(indexInitializer.prepareRebuild()).thenReturn(plan);
        when(productService.syncAllToSearchIndex()).thenReturn(4L);
        when(indexInitializer.activateRebuild(plan, 4L)).thenReturn(false);

        initializer.initializeIndex();

        verify(searchIndexTarget).clearWriteIndex();
        verify(indexInitializer).abortRebuild(plan);
    }

    @Test
    void fallsBackToExistingIndexWhenStagingCannotBePrepared() {
        when(indexInitializerProvider.getIfAvailable()).thenReturn(indexInitializer);
        when(indexInitializer.prepareRebuild()).thenReturn(null);

        initializer.initializeIndex();

        verify(indexInitializer).ensureIndexExists();
        verify(productService).syncAllToSearchIndex();
        verify(searchIndexTarget, never()).useWriteIndex(any());
        verify(indexInitializer, never()).abortRebuild(any());
        verify(indexInitializer, never()).activateRebuild(any(), anyLong());
    }

    @Test
    void syncsExistingIndexWhenOpenSearchInitializerIsUnavailable() {
        when(indexInitializerProvider.getIfAvailable()).thenReturn(null);

        initializer.initializeIndex();

        verify(productService).syncAllToSearchIndex();
        verify(searchIndexTarget, never()).useWriteIndex(any());
    }

    @Test
    void swallowsFallbackSyncFailure() {
        when(indexInitializerProvider.getIfAvailable()).thenReturn(indexInitializer);
        when(indexInitializer.prepareRebuild()).thenReturn(null);
        when(productService.syncAllToSearchIndex()).thenThrow(new RuntimeException("boom"));

        initializer.initializeIndex();

        verify(indexInitializer).ensureIndexExists();
        verify(productService).syncAllToSearchIndex();
    }
}
