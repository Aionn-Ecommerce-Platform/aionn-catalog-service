package com.aionn.catalog.infrastructure.search;

import org.springframework.stereotype.Component;

/**
 * Routes search writes to a staging index while a startup rebuild is in progress.
 * Reads always target the configured index/alias, so the live index stays searchable
 * until the rebuilt index is verified and the alias is switched.
 */
@Component
public class SearchIndexTarget {

    private volatile String writeIndexOverride;

    public String writeIndex(String configuredIndex) {
        String override = writeIndexOverride;
        return override != null ? override : configuredIndex;
    }

    public void useWriteIndex(String indexName) {
        this.writeIndexOverride = indexName;
    }

    public void clearWriteIndex() {
        this.writeIndexOverride = null;
    }
}
