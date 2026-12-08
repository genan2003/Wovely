package com.wovely.search.index;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.common.events.ProductChanged;
import com.wovely.common.events.StockChanged;

/**
 * Applies events to the listings index (PLAN.md 8.2). Each document has two independent version streams: the listing
 * ({@code version}, from products) and its stock ({@code stockVersion}, from inventory). Both are written with
 * scripted upserts that only move forward, so redelivered, duplicate and out-of-order events change nothing, in
 * whichever order the two streams arrive. A stock event for a listing the index hasn't seen yet creates a stub
 * without {@code forSale}, which searches never return.
 *
 * <p>Listings that are no longer for sale are kept as hidden documents with their version, never deleted: a late,
 * older "approved" event must not bring an archived listing back.
 */
@Component
public class ListingWriter {

    /** Equal versions re-apply (same state, e.g. a snapshot after an event); older ones are ignored. */
    static final String PRODUCT_SCRIPT = """
            if (ctx._source.version != null && ctx._source.version > params.version) { ctx.op = 'none'; }
            else { ctx._source.putAll(params.doc); }""";

    static final String STOCK_SCRIPT = """
            if (ctx._source.stockVersion != null && ctx._source.stockVersion >= params.version) { ctx.op = 'none'; }
            else { ctx._source.stockQuantity = params.quantity; ctx._source.stockVersion = params.version;
                   ctx._source.inStock = params.quantity > 0; }""";

    private final OpenSearchHttp os;
    private final IndexManager indices;

    public ListingWriter(OpenSearchHttp os, IndexManager indices) {
        this.os = os;
        this.indices = indices;
    }

    /** One listing state, to every index that must see it. */
    public void apply(ProductChanged event) {
        write(indices.writeTargets(), List.of(productOp(event)));
    }

    /** One stock level, to every index that must see it. */
    public void apply(StockChanged event) {
        write(indices.writeTargets(), List.of(stockOp(event.productId(), event.stockQuantity(), event.version())));
    }

    /** A snapshot page into one index (a reindex): the listing and its stock with inventory's version. */
    public void load(String index, List<SnapshotItem> items) {
        List<Op> ops = new ArrayList<>();
        for (SnapshotItem item : items) {
            ops.add(productOp(item.product()));
            ops.add(stockOp(item.product().productId(), item.stockQuantity(), item.stockVersion()));
        }
        write(List.of(index), ops);
    }

    /** What products' snapshot returns per listing. */
    public record SnapshotItem(ProductChanged product, int stockQuantity, long stockVersion) {
    }

    record Op(String id, Map<String, Object> body) {
    }

    static Op productOp(ProductChanged e) {
        Map<String, Object> params = Map.of("version", e.version(), "doc", document(e));
        return new Op(e.productId(), scripted(PRODUCT_SCRIPT, params));
    }

    static Op stockOp(String productId, int quantity, long version) {
        Map<String, Object> params = Map.of("version", version, "quantity", Math.max(0, quantity));
        return new Op(productId, scripted(STOCK_SCRIPT, params));
    }

    private static Map<String, Object> scripted(String source, Map<String, Object> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("script", Map.of("source", source, "lang", "painless", "params", params));
        body.put("scripted_upsert", true);
        body.put("upsert", Map.of());
        return body;
    }

    /** The searchable fields of a listing; nulls are written too, so a cleared field is cleared in the index. */
    static Map<String, Object> document(ProductChanged e) {
        Map<String, Object> d = new HashMap<>();
        d.put("productId", e.productId());
        d.put("sellerId", e.sellerId());
        d.put("version", e.version());
        d.put("status", e.status());
        d.put("forSale", e.forSale());
        d.put("name", e.name());
        d.put("description", e.description());
        d.put("category", e.category());
        d.put("categoryPath", e.categoryPath());
        d.put("materials", e.materials() == null ? List.of() : e.materials());
        d.put("city", e.city());
        d.put("region", e.region());
        d.put("location", e.latitude() == null || e.longitude() == null || !validCoordinates(e.latitude(), e.longitude())
                ? null : Map.of("lat", e.latitude(), "lon", e.longitude()));
        d.put("deliveryEmission", e.deliveryEmission());
        d.put("localPickup", e.localPickup());
        d.put("handmade", e.handmade());
        d.put("priceCents", e.priceCents());
        d.put("cover", e.cover() == null ? null : coverMap(e.cover()));
        d.put("ratingAverage", e.ratingAverage());
        d.put("reviewCount", e.reviewCount());
        d.put("listedAt", e.listedAt() == null ? null : e.listedAt().toString());
        return d;
    }

    private static Map<String, Object> coverMap(ProductChanged.Cover c) {
        Map<String, Object> m = new HashMap<>();
        m.put("mediaId", c.mediaId());
        m.put("alt", c.alt());
        m.put("width", c.width());
        m.put("height", c.height());
        m.put("urls", c.urls() == null ? Map.of() : c.urls());
        return m;
    }

    static boolean validCoordinates(double lat, double lon) {
        return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180;
    }

    private void write(List<String> targets, List<Op> ops) {
        if (targets.isEmpty()) {
            throw new IllegalStateException("No search index to write to yet");
        }
        StringBuilder nd = new StringBuilder();
        try {
            for (String index : targets) {
                for (Op op : ops) {
                    nd.append(OpenSearchHttp.JSON.writeValueAsString(Map.of("update",
                            Map.of("_index", index, "_id", op.id(), "retry_on_conflict", 5)))).append('\n');
                    nd.append(OpenSearchHttp.JSON.writeValueAsString(op.body())).append('\n');
                }
            }
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Unserialisable listing", e);
        }
        JsonNode res = os.bulk(nd.toString());
        if (res.path("errors").asBoolean(false)) {
            for (JsonNode item : res.path("items")) {
                JsonNode error = item.path("update").path("error");
                if (!error.isMissingNode()) {
                    throw new OpenSearchHttp.OpenSearchException(item.path("update").path("status").asInt(500),
                            error.path("type").asText(), error.path("reason").asText());
                }
            }
        }
    }
}
