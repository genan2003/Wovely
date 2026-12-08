package com.wovely.search.photos;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.common.media.MediaFeatures;
import com.wovely.common.money.Money;
import com.wovely.search.config.PhotoProperties;
import com.wovely.search.index.IndexManager;
import com.wovely.search.index.OpenSearchHttp;

/**
 * "Which of my listings is this?" (PLAN.md 7.3, ADR 0008): a seller's photo against the photos of their own
 * listings only.
 *
 * <ol>
 *   <li>Media analyses the photo, checking that the caller owns it.</li>
 *   <li>With an embedding: k-NN (HNSW, cosine) restricted to the caller's listings and the same model.</li>
 *   <li>Without one (vision down): pHash Hamming distance over the caller's listing photos, near-duplicates only.</li>
 *   <li>Best photo per listing, top {@code matches}, with the listing's name, cover, price and stock.</li>
 * </ol>
 */
@Service
public class PhotoLookupService {

    public enum Method { EMBEDDING, PHASH, NONE }

    /** A listing that looks like the photo; {@code similarity} 0–1 (cosine, or 1 − bits/64 for pHash). */
    public record Match(String productId, String name, BigDecimal price, long priceCents, List<Map<String, Object>> images,
            int stockQuantity, String status, double similarity) {
    }

    public record Result(Method method, List<Match> matches) {
    }

    /** k-NN candidates: several photos may belong to one listing. */
    static final int CANDIDATES = 50;

    private final OpenSearchHttp os;
    private final MediaFeaturesClient media;
    private final PhotoProperties props;
    private final IndexManager listings;

    public PhotoLookupService(OpenSearchHttp os, MediaFeaturesClient media, PhotoProperties props, IndexManager listings) {
        this.os = os;
        this.media = media;
        this.props = props;
        this.listings = listings;
    }

    public Result lookup(String mediaId, String sellerId) {
        MediaFeatures f = media.analyze(mediaId, sellerId);
        if (f.hasEmbedding() && f.embedding().size() == props.dimensions()) {
            return result(Method.EMBEDDING, os.post("/" + props.index() + "/_search", knnQuery(f, sellerId)), sellerId,
                    score -> Math.max(0, 2 * score - 1)); // lucene cosinesimil score = (1 + cos) / 2
        }
        if (f.phash() != null) {
            return result(Method.PHASH, os.post("/" + props.index() + "/_search", phashQuery(f.phash(), sellerId)), sellerId,
                    score -> score / 64.0); // script score = 64 − differing bits
        }
        return new Result(Method.NONE, List.of());
    }

    static Map<String, Object> ownListingPhotos(String sellerId) {
        return Map.of("bool", Map.of("filter", List.of(
                Map.of("term", Map.of("sellerId", sellerId)),
                Map.of("term", Map.of("forLookup", true)))));
    }

    Map<String, Object> knnQuery(MediaFeatures f, String sellerId) {
        Map<String, Object> filter = Map.of("bool", Map.of("filter", List.of(
                Map.of("term", Map.of("sellerId", sellerId)),
                Map.of("term", Map.of("forLookup", true)),
                Map.of("term", Map.of("embeddingModel", f.embeddingModel())))));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", CANDIDATES);
        body.put("_source", List.of("productId"));
        body.put("query", Map.of("knn", Map.of("embedding", Map.of("vector", f.embedding(), "k", CANDIDATES, "filter", filter))));
        return body;
    }

    Map<String, Object> phashQuery(long phash, String sellerId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", CANDIDATES);
        body.put("_source", List.of("productId"));
        body.put("min_score", 64 - props.maxPhashDistance());
        body.put("query", Map.of("script_score", Map.of(
                "query", Map.of("bool", Map.of("filter", List.of(
                        Map.of("term", Map.of("sellerId", sellerId)),
                        Map.of("term", Map.of("forLookup", true)),
                        Map.of("exists", Map.of("field", "phash"))))),
                "script", Map.of("lang", "painless",
                        "source", "long h = params.h; return 64 - Long.bitCount(doc['phash'].value ^ h);",
                        "params", Map.of("h", phash)))));
        return body;
    }

    private Result result(Method method, JsonNode res, String sellerId, java.util.function.DoubleUnaryOperator similarity) {
        Map<String, Double> best = new LinkedHashMap<>();
        for (JsonNode hit : res.path("hits").path("hits")) {
            String productId = hit.path("_source").path("productId").asText(null);
            if (productId != null && !best.containsKey(productId)) {
                best.put(productId, Math.round(similarity.applyAsDouble(hit.path("_score").asDouble()) * 100) / 100.0);
            }
            if (best.size() == props.matches()) break;
        }
        return new Result(method, describe(best, sellerId));
    }

    /** Listing details from the listings index; a listing missing there or not the caller's is dropped. */
    @SuppressWarnings("unchecked")
    private List<Match> describe(Map<String, Double> best, String sellerId) {
        if (best.isEmpty()) {
            return List.of();
        }
        JsonNode docs = os.post("/" + listings.alias() + "/_mget", Map.of("ids", new ArrayList<>(best.keySet())));
        Map<String, JsonNode> byId = new LinkedHashMap<>();
        for (JsonNode d : docs.path("docs")) {
            if (d.path("found").asBoolean(false)) byId.put(d.path("_id").asText(), d.path("_source"));
        }
        List<Match> out = new ArrayList<>();
        best.forEach((id, sim) -> {
            JsonNode s = byId.get(id);
            if (s == null || !sellerId.equals(s.path("sellerId").asText())) {
                return;
            }
            long cents = s.path("priceCents").asLong();
            List<Map<String, Object>> images = s.path("cover").isObject()
                    ? List.of(OpenSearchHttp.JSON.convertValue(s.path("cover"), Map.class)) : List.of();
            out.add(new Match(id, s.path("name").asText(), Money.toDecimal(cents), cents, images,
                    s.path("stockQuantity").asInt(0), s.path("status").asText(null), sim));
        });
        return out;
    }
}
