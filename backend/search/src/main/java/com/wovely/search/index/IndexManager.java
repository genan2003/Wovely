package com.wovely.search.index;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.search.config.SearchProperties;

/**
 * Index lifecycle (PLAN.md 8.2, ADR 0007). Searches read the alias {@code wovely-listings}, which points at one
 * concrete index {@code wovely-listings-<epoch ms>}. A reindex fills a new index, reachable through the second alias
 * {@code wovely-listings-building} so live events update it too, then moves both aliases in one atomic
 * {@code _aliases} call and deletes the old index: searches never see a half-filled index.
 *
 * <p>Both aliases live in OpenSearch, so several search instances agree on where to write.
 */
@Component
public class IndexManager {

    private static final Logger log = LoggerFactory.getLogger(IndexManager.class);
    private static final AtomicLong LAST_NAME = new AtomicLong();

    private final OpenSearchHttp os;
    private final SearchProperties props;
    private final String definition;

    public IndexManager(OpenSearchHttp os, SearchProperties props) {
        this.os = os;
        this.props = props;
        this.definition = readDefinition();
    }

    public String alias() {
        return props.alias();
    }

    /** The index searches read, or null before the first index is ready. */
    public String liveIndex() {
        List<String> indices = indicesOf(props.alias());
        return indices.isEmpty() ? null : indices.get(0);
    }

    /** The index a reindex is filling, or null. */
    public String buildingIndex() {
        List<String> indices = indicesOf(props.buildingAlias());
        return indices.isEmpty() ? null : indices.get(0);
    }

    /** Every index an event must reach: the live one and the one being built. */
    public List<String> writeTargets() {
        Set<String> targets = new LinkedHashSet<>(indicesOf(props.alias()));
        targets.addAll(indicesOf(props.buildingAlias()));
        return new ArrayList<>(targets);
    }

    /**
     * Start-up: makes sure events have somewhere to go. With neither alias present (first start, or OpenSearch was
     * wiped), an empty index is created behind the building alias.
     *
     * @return true when there is no live index yet, i.e. the catalog must be loaded from a snapshot
     */
    public boolean ensureWritable() {
        if (liveIndex() != null) {
            return false;
        }
        if (buildingIndex() == null) {
            String index = createIndex();
            setBuilding(index);
            log.info("No search index yet: created {} for the first load", index);
        }
        return true;
    }

    /** A new, empty index with the listings mapping. */
    public String createIndex() {
        long stamp = LAST_NAME.accumulateAndGet(System.currentTimeMillis(), (last, now) -> Math.max(last + 1, now));
        String name = props.alias() + "-" + stamp;
        os.put("/" + name, definition);
        return name;
    }

    /**
     * Puts {@code index} behind the building alias. A build left over by a crashed reindex is dropped (unless it is
     * the live index), so events stop writing to it and it doesn't leak.
     */
    public void setBuilding(String index) {
        List<String> stale = indicesOf(props.buildingAlias()).stream().filter(old -> !old.equals(index)).toList();
        List<String> live = indicesOf(props.alias());
        List<Map<String, Object>> actions = new ArrayList<>();
        for (String old : stale) {
            actions.add(Map.of("remove", Map.of("index", old, "alias", props.buildingAlias())));
        }
        actions.add(Map.of("add", Map.of("index", index, "alias", props.buildingAlias())));
        os.post("/_aliases", Map.of("actions", actions));
        stale.stream().filter(old -> !live.contains(old)).forEach(this::abandon);
    }

    /**
     * Makes {@code index} the live one in one atomic step and deletes the indices it replaces.
     *
     * @return the indices that were deleted
     */
    public List<String> promote(String index) {
        os.post("/" + index + "/_refresh", null);
        List<String> previous = indicesOf(props.alias());
        List<Map<String, Object>> actions = new ArrayList<>();
        for (String old : previous) {
            actions.add(Map.of("remove", Map.of("index", old, "alias", props.alias())));
        }
        actions.add(Map.of("add", Map.of("index", index, "alias", props.alias())));
        if (indicesOf(props.buildingAlias()).contains(index)) {
            actions.add(Map.of("remove", Map.of("index", index, "alias", props.buildingAlias())));
        }
        os.post("/_aliases", Map.of("actions", actions));
        List<String> deleted = previous.stream().filter(old -> !old.equals(index)).toList();
        deleted.forEach(old -> os.delete("/" + old));
        log.info("Search index {} is live{}", index, deleted.isEmpty() ? "" : ", replaced " + deleted);
        return deleted;
    }

    /** Drops a failed build: its alias and the index. */
    public void abandon(String index) {
        try {
            os.delete("/" + index);
        } catch (OpenSearchHttp.OpenSearchException e) {
            log.warn("Could not delete abandoned index {}: {}", index, e.getMessage());
        }
    }

    public void refresh() {
        for (String index : writeTargets()) {
            os.post("/" + index + "/_refresh", null);
        }
    }

    List<String> indicesOf(String alias) {
        JsonNode res;
        try {
            res = os.get("/_alias/" + alias);
        } catch (OpenSearchHttp.OpenSearchException e) {
            if (e.status() == 404) {
                return List.of();
            }
            throw e;
        }
        List<String> out = new ArrayList<>();
        res.fieldNames().forEachRemaining(out::add);
        out.sort(String::compareTo);
        return out;
    }

    private static String readDefinition() {
        try (InputStream in = new ClassPathResource("opensearch/listings-index.json").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Missing opensearch/listings-index.json", e);
        }
    }
}
