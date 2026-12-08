package com.wovely.search.photos;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.common.events.MediaAnalyzed;
import com.wovely.common.events.ProductChanged;
import com.wovely.common.media.MediaFeatures;
import com.wovely.search.config.PhotoProperties;
import com.wovely.search.index.OpenSearchHttp;

/**
 * The photos index for "find by photo" (PLAN.md 7.3, ADR 0008): one document per listing photo, id = media id.
 *
 * <p>Two independent sources, merged like the listings index merges listing and stock:
 * <ul>
 *   <li><b>Membership</b> from {@code ProductChanged} (which photos the listing has, its seller, whether it can be
 *       looked up: anything but ARCHIVED), guarded by {@code productVersion}. Photos the listing no longer has are
 *       switched off by the same version.</li>
 *   <li><b>Features</b> (pHash, embedding) from media, immutable per photo, written whenever they are fetched.</li>
 * </ul>
 * A document without {@code forLookup} (features arrived first) is never returned.
 */
@Component
public class PhotoIndex {

    private static final Logger log = LoggerFactory.getLogger(PhotoIndex.class);

    static final String MEMBERSHIP_SCRIPT = """
            if (ctx._source.productVersion != null && ctx._source.productVersion > params.version) { ctx.op = 'none'; }
            else { ctx._source.mediaId = params.mediaId; ctx._source.productId = params.productId;
                   ctx._source.sellerId = params.sellerId; ctx._source.productVersion = params.version;
                   ctx._source.forLookup = params.forLookup; }""";

    static final String REMOVED_SCRIPT = """
            if (ctx._source.productVersion == null || ctx._source.productVersion <= params.version) {
              ctx._source.forLookup = false; ctx._source.productVersion = params.version; } else { ctx.op = 'noop'; }""";

    static final String FEATURES_SCRIPT = """
            ctx._source.mediaId = params.mediaId;
            if (ctx._source.sellerId == null) { ctx._source.sellerId = params.ownerId; }
            if (params.phash != null) { ctx._source.phash = params.phash; }
            if (params.embedding != null) { ctx._source.embedding = params.embedding;
                                            ctx._source.embeddingModel = params.model; }""";

    private final OpenSearchHttp os;
    private final MediaFeaturesClient media;
    private final PhotoProperties props;

    public PhotoIndex(OpenSearchHttp os, MediaFeaturesClient media, PhotoProperties props) {
        this.os = os;
        this.media = media;
        this.props = props;
    }

    public String name() {
        return props.index();
    }

    /** Creates the index on first start; idempotent. */
    public void ensure() {
        if (os.exists("/" + props.index())) {
            return;
        }
        try {
            os.put("/" + props.index(), definition(props.dimensions()));
            log.info("Created photos index {} ({} dimensions)", props.index(), props.dimensions());
        } catch (OpenSearchHttp.OpenSearchException e) {
            if (!"resource_already_exists_exception".equals(e.type())) {
                throw e;
            }
        }
    }

    /** A listing's photos as of this event, with their features (one batch request to media). */
    public void apply(ProductChanged e) {
        apply(List.of(e));
    }

    /** Several listings at once (reindex pages). */
    public void apply(List<ProductChanged> events) {
        List<String> ids = events.stream().flatMap(e -> e.photoIds().stream()).distinct().toList();
        Map<String, MediaFeatures> features = ids.isEmpty() ? Map.of()
                : media.features(ids).stream().collect(Collectors.toMap(MediaFeatures::mediaId, f -> f, (a, b) -> a));
        StringBuilder nd = new StringBuilder();
        for (ProductChanged e : events) {
            boolean lookup = !"ARCHIVED".equals(e.status());
            for (String mediaId : e.photoIds()) {
                Map<String, Object> params = new HashMap<>();
                params.put("mediaId", mediaId);
                params.put("productId", e.productId());
                params.put("sellerId", e.sellerId());
                params.put("version", e.version());
                params.put("forLookup", lookup);
                append(nd, mediaId, MEMBERSHIP_SCRIPT, params);
                MediaFeatures f = features.get(mediaId);
                if (f != null) {
                    append(nd, mediaId, FEATURES_SCRIPT, featureParams(f));
                }
            }
        }
        if (!nd.isEmpty()) {
            bulk(nd.toString());
        }
        for (ProductChanged e : events) {
            switchOffOthers(e);
        }
    }

    /** Features of one photo that was analysed after its listing was indexed. */
    public void apply(MediaAnalyzed e) {
        if (e.attachedTo() == null || !e.attachedTo().startsWith("listing:")) {
            return;
        }
        List<MediaFeatures> got = media.features(List.of(e.mediaId()));
        if (got.isEmpty()) {
            return; // deleted meanwhile
        }
        Map<String, Object> params = featureParams(got.get(0));
        params.put("productId", e.attachedTo().substring("listing:".length()));
        StringBuilder nd = new StringBuilder();
        append(nd, e.mediaId(), FEATURES_SCRIPT, params);
        bulk(nd.toString());
    }

    private void switchOffOthers(ProductChanged e) {
        Map<String, Object> query = Map.of("bool", Map.of(
                "filter", List.of(Map.of("term", Map.of("productId", e.productId()))),
                "must_not", e.photoIds().isEmpty() ? List.of() : List.of(Map.of("terms", Map.of("mediaId", e.photoIds())))));
        Map<String, Object> body = Map.of("query", query,
                "script", Map.of("source", REMOVED_SCRIPT, "lang", "painless", "params", Map.of("version", e.version())));
        os.post("/" + props.index() + "/_update_by_query?conflicts=proceed&refresh=false", body);
    }

    private static Map<String, Object> featureParams(MediaFeatures f) {
        Map<String, Object> p = new HashMap<>();
        p.put("mediaId", f.mediaId());
        p.put("ownerId", f.ownerId());
        p.put("phash", f.phash());
        p.put("embedding", f.hasEmbedding() ? f.embedding() : null);
        p.put("model", f.embeddingModel());
        return p;
    }

    private void append(StringBuilder nd, String id, String script, Map<String, Object> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("script", Map.of("source", script, "lang", "painless", "params", params));
        body.put("scripted_upsert", true);
        body.put("upsert", Map.of());
        try {
            nd.append(OpenSearchHttp.JSON.writeValueAsString(Map.of("update",
                    Map.of("_index", props.index(), "_id", id, "retry_on_conflict", 5)))).append('\n');
            nd.append(OpenSearchHttp.JSON.writeValueAsString(body)).append('\n');
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Unserialisable photo", ex);
        }
    }

    private void bulk(String ndjson) {
        JsonNode res = os.bulk(ndjson);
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

    public void refresh() {
        os.post("/" + props.index() + "/_refresh", null);
    }

    static String definition(int dimensions) {
        try (InputStream in = new ClassPathResource("opensearch/photos-index.json").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("__DIMENSIONS__", String.valueOf(dimensions));
        } catch (IOException e) {
            throw new IllegalStateException("Missing opensearch/photos-index.json", e);
        }
    }

    /** For the lookup: listing ids that are still for lookup, in order. */
    static List<String> distinctProducts(List<String> productIds, int limit) {
        List<String> out = new ArrayList<>();
        for (String id : productIds) {
            if (!out.contains(id)) out.add(id);
            if (out.size() == limit) break;
        }
        return out;
    }

}
