package com.wovely.search.services;

import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.wovely.search.config.SearchProperties;
import com.wovely.search.index.ListingWriter;

/**
 * Reads products' catalog snapshot ({@code GET /internal/products/snapshot}, internal API key through the shared
 * {@link RestTemplate}), one page at a time, for a full reindex (PLAN.md 8.2).
 */
@Component
public class CatalogSnapshotClient {

    /** {@code next} is the cursor for the following page; null after the last one. */
    public record Page(List<ListingWriter.SnapshotItem> items, String next) {
    }

    private final RestTemplate rest;
    private final SearchProperties props;

    public CatalogSnapshotClient(RestTemplate rest, SearchProperties props) {
        this.rest = rest;
        this.props = props;
    }

    public Page page(String after) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(props.snapshotUrl())
                .queryParam("limit", props.snapshotPageSize());
        if (after != null) {
            uri.queryParam("after", after);
        }
        Page page = rest.getForObject(uri.build().toUri(), Page.class);
        return page == null ? new Page(List.of(), null) : page;
    }
}
