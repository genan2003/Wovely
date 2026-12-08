package com.wovely.search.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Search service settings (PLAN.md 8.2).
 *
 * @param opensearchUrl     OpenSearch base URL, e.g. {@code http://opensearch:9200}
 * @param alias             the alias searches read; it points at exactly one index ({@code <alias>-<epoch ms>})
 * @param snapshotUrl       products' {@code /internal/products/snapshot}, the source of a full reindex
 * @param snapshotPageSize  listings per snapshot page
 * @param bootstrapRetry    wait between attempts when the first index can't be filled yet (products not up)
 * @param requestTimeout    timeout of one OpenSearch request
 */
@ConfigurationProperties(prefix = "search")
public record SearchProperties(String opensearchUrl, String alias, String snapshotUrl, int snapshotPageSize,
        Duration bootstrapRetry, Duration requestTimeout) {

    public SearchProperties {
        alias = alias == null || alias.isBlank() ? "wovely-listings" : alias;
        snapshotPageSize = snapshotPageSize <= 0 ? 200 : snapshotPageSize;
        bootstrapRetry = bootstrapRetry == null ? Duration.ofSeconds(5) : bootstrapRetry;
        requestTimeout = requestTimeout == null ? Duration.ofSeconds(10) : requestTimeout;
    }

    /** Second alias: the index a running reindex is filling, which live events must update too. */
    public String buildingAlias() {
        return alias + "-building";
    }
}
