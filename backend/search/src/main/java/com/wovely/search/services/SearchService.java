package com.wovely.search.services;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.wovely.common.money.Money;
import com.wovely.search.index.IndexManager;
import com.wovely.search.index.OpenSearchHttp;
import com.wovely.search.payload.SearchResult;

/**
 * Catalog search over the listings index (PLAN.md 8.2, ADR 0007).
 *
 * <ul>
 *   <li><b>Text</b>: name, materials, category path and description, each analysed three ways (folded, English and
 *       Romanian stemming), with fuzziness for typos ("pulovr" finds "pulover"); a name phrase match ranks first.
 *       Queries of up to two words need every word, longer ones three quarters of them.</li>
 *   <li><b>Facets</b>: category, materials, delivery emission, price and rating ranges. Counts are disjunctive: each
 *       facet is counted with every <em>other</em> active facet filter, and the facet filters are applied to the hits
 *       as a post-filter, so picking "wool" still shows how many "linen" listings there are.</li>
 *   <li><b>Near me</b>: {@code near} + optional {@code radiusKm}; hits carry their distance and can be sorted by it.</li>
 * </ul>
 * Only listings with {@code forSale} (status APPROVED) are ever returned.
 */
@Service
public class SearchService {

    static final List<String> TEXT_FIELDS = List.of("name^4", "name.en^3", "name.ro^3", "materials.text^2",
            "materials.ro^2", "categoryPath.text^2", "description", "description.en", "description.ro");

    /** Price facet, in RON. */
    static final double[][] PRICE_RANGES = { { 0, 50 }, { 50, 100 }, { 100, 250 }, { 250, 500 }, { 500, -1 } };
    static final double[] RATING_FLOORS = { 4, 3 };

    private final OpenSearchHttp os;
    private final IndexManager indices;

    public SearchService(OpenSearchHttp os, IndexManager indices) {
        this.os = os;
        this.indices = indices;
    }

    public SearchResult search(SearchQuery q) {
        JsonNode res = os.post("/" + indices.alias() + "/_search", body(q));
        List<SearchResult.Hit> items = new ArrayList<>();
        for (JsonNode hit : res.path("hits").path("hits")) {
            items.add(toHit(hit.path("_source"), q.near()));
        }
        JsonNode aggs = res.path("aggregations");
        SearchResult.Facets facets = new SearchResult.Facets(buckets(aggs, "category"), buckets(aggs, "materials"),
                buckets(aggs, "deliveryEmission"), ranges(aggs, "price", 100), ranges(aggs, "rating", 1));
        return new SearchResult(res.path("hits").path("total").path("value").asLong(), q.page(), q.size(),
                q.sort().name().toLowerCase(Locale.ROOT), items, facets);
    }

    /** Listing names for the search box, as the buyer types. */
    public List<SearchResult.Suggestion> suggest(String prefix, int limit) {
        String text = prefix == null ? "" : prefix.trim();
        if (text.isEmpty()) {
            return List.of();
        }
        if (text.length() > SearchQuery.MAX_QUERY_LENGTH) {
            text = text.substring(0, SearchQuery.MAX_QUERY_LENGTH);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("size", Math.max(1, Math.min(limit, 10)));
        body.put("_source", List.of("productId", "name"));
        body.put("query", Map.of("bool", Map.of(
                "must", List.of(Map.of("multi_match", Map.of("query", text, "type", "bool_prefix",
                        "fields", List.of("name.suggest", "name.suggest._2gram", "name.suggest._3gram")))),
                "filter", List.of(term("forSale", true)))));
        JsonNode res = os.post("/" + indices.alias() + "/_search", body);
        List<SearchResult.Suggestion> out = new ArrayList<>();
        for (JsonNode hit : res.path("hits").path("hits")) {
            out.add(new SearchResult.Suggestion(hit.path("_source").path("productId").asText(),
                    hit.path("_source").path("name").asText()));
        }
        return out;
    }

    // ------------------------------------------------------------------ query

    static Map<String, Object> body(SearchQuery q) {
        Map<String, Object> facetFilters = facetFilters(q);

        Map<String, Object> bool = new LinkedHashMap<>();
        if (q.q() != null) {
            bool.put("must", List.of(textQuery(q.q())));
        }
        bool.put("filter", baseFilters(q));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", q.page() * q.size());
        body.put("size", q.size());
        body.put("track_total_hits", true);
        body.put("query", Map.of("bool", bool));
        if (!facetFilters.isEmpty()) {
            body.put("post_filter", Map.of("bool", Map.of("filter", new ArrayList<>(facetFilters.values()))));
        }
        body.put("aggs", aggregations(facetFilters));
        body.put("sort", sort(q));
        return body;
    }

    static Map<String, Object> textQuery(String text) {
        Map<String, Object> multi = new LinkedHashMap<>();
        multi.put("query", text);
        multi.put("type", "best_fields");
        multi.put("fields", TEXT_FIELDS);
        multi.put("fuzziness", "AUTO");
        multi.put("prefix_length", 1);
        multi.put("minimum_should_match", "2<75%");
        return Map.of("bool", Map.of("should", List.of(
                Map.of("multi_match", multi),
                Map.of("match_phrase", Map.of("name", Map.of("query", text, "boost", 3)))),
                "minimum_should_match", 1));
    }

    static List<Object> baseFilters(SearchQuery q) {
        List<Object> filters = new ArrayList<>();
        filters.add(term("forSale", true));
        if (q.categoryPath() != null) {
            filters.add(Map.of("prefix", Map.of("categoryPath", q.categoryPath())));
        }
        if (q.handmade()) {
            filters.add(term("handmade", true));
        }
        if (q.localPickup()) {
            filters.add(term("localPickup", true));
        }
        if (q.inStock()) {
            filters.add(term("inStock", true));
        }
        if (q.city() != null) {
            filters.add(Map.of("bool", Map.of("should", List.of(term("city", q.city()), term("region", q.city())),
                    "minimum_should_match", 1)));
        }
        if (q.near() != null && q.radiusKm() != null) {
            filters.add(Map.of("geo_distance", Map.of("distance", q.radiusKm() + "km",
                    "location", Map.of("lat", q.near().lat(), "lon", q.near().lon()))));
        }
        return filters;
    }

    /** Filters that belong to a facet, by facet name; only the active ones. */
    static Map<String, Object> facetFilters(SearchQuery q) {
        Map<String, Object> f = new LinkedHashMap<>();
        if (!q.categories().isEmpty()) {
            f.put("category", Map.of("terms", Map.of("category", q.categories())));
        }
        if (!q.materials().isEmpty()) {
            f.put("materials", Map.of("terms", Map.of("materials", q.materials())));
        }
        if (!q.emissionLevels().isEmpty()) {
            f.put("deliveryEmission", Map.of("terms", Map.of("deliveryEmission", q.emissionLevels())));
        }
        if (q.minCents() != null || q.maxCents() != null) {
            Map<String, Object> range = new LinkedHashMap<>();
            if (q.minCents() != null) range.put("gte", q.minCents());
            if (q.maxCents() != null) range.put("lte", q.maxCents());
            f.put("price", Map.of("range", Map.of("priceCents", range)));
        }
        if (q.minRating() != null) {
            f.put("rating", Map.of("range", Map.of("ratingAverage", Map.of("gte", q.minRating()))));
        }
        return f;
    }

    static Map<String, Object> aggregations(Map<String, Object> facetFilters) {
        Map<String, Object> aggs = new LinkedHashMap<>();
        aggs.put("category", facet("category", facetFilters, Map.of("terms", Map.of("field", "category", "size", 20))));
        aggs.put("materials", facet("materials", facetFilters, Map.of("terms", Map.of("field", "materials", "size", 30))));
        aggs.put("deliveryEmission", facet("deliveryEmission", facetFilters,
                Map.of("terms", Map.of("field", "deliveryEmission", "size", 3))));
        List<Map<String, Object>> price = new ArrayList<>();
        for (double[] r : PRICE_RANGES) {
            Map<String, Object> range = new LinkedHashMap<>();
            range.put("key", priceKey(r));
            range.put("from", Math.round(r[0] * 100));
            if (r[1] >= 0) range.put("to", Math.round(r[1] * 100));
            price.add(range);
        }
        aggs.put("price", facet("price", facetFilters, Map.of("range", Map.of("field", "priceCents", "ranges", price))));
        List<Map<String, Object>> rating = new ArrayList<>();
        for (double floor : RATING_FLOORS) {
            rating.add(Map.of("key", (int) floor + "+", "from", floor));
        }
        aggs.put("rating", facet("rating", facetFilters, Map.of("range", Map.of("field", "ratingAverage", "ranges", rating))));
        return aggs;
    }

    /** A facet counted under every other active facet filter (disjunctive faceting). */
    private static Map<String, Object> facet(String name, Map<String, Object> facetFilters, Map<String, Object> agg) {
        List<Object> others = facetFilters.entrySet().stream().filter(e -> !e.getKey().equals(name))
                .map(Map.Entry::getValue).toList();
        return Map.of("filter", Map.of("bool", Map.of("filter", others)), "aggs", Map.of("values", agg));
    }

    static String priceKey(double[] r) {
        return r[1] < 0 ? (int) r[0] + "+" : (int) r[0] + "-" + (int) r[1];
    }

    static List<Object> sort(SearchQuery q) {
        List<Object> sort = new ArrayList<>();
        switch (q.sort()) {
            case RELEVANCE -> sort.add("_score");
            case NEWEST -> sort.add(Map.of("listedAt", Map.of("order", "desc", "missing", "_last")));
            case PRICE_ASC -> sort.add(Map.of("priceCents", "asc"));
            case PRICE_DESC -> sort.add(Map.of("priceCents", "desc"));
            case RATING -> {
                sort.add(Map.of("ratingAverage", "desc"));
                sort.add(Map.of("reviewCount", "desc"));
            }
            case DISTANCE -> sort.add(Map.of("_geo_distance", Map.of(
                    "location", Map.of("lat", q.near().lat(), "lon", q.near().lon()), "order", "asc", "unit", "km")));
        }
        if (q.sort() != SearchQuery.Sort.NEWEST) {
            sort.add(Map.of("listedAt", Map.of("order", "desc", "missing", "_last")));
        }
        sort.add(Map.of("productId", "asc")); // stable pages
        return sort;
    }

    private static Map<String, Object> term(String field, Object value) {
        return Map.of("term", Map.of(field, value));
    }

    // ------------------------------------------------------------------ results

    @SuppressWarnings("unchecked")
    static SearchResult.Hit toHit(JsonNode s, SearchQuery.GeoPoint near) {
        long cents = s.path("priceCents").asLong();
        BigDecimal price = Money.toDecimal(cents);
        List<Map<String, Object>> images = s.path("cover").isObject()
                ? List.of(OpenSearchHttp.JSON.convertValue(s.path("cover"), Map.class))
                : List.of();
        Double distance = null;
        JsonNode loc = s.path("location");
        if (near != null && loc.isObject()) {
            distance = Math.round(haversineKm(near.lat(), near.lon(), loc.path("lat").asDouble(), loc.path("lon").asDouble())
                    * 10) / 10.0;
        }
        return new SearchResult.Hit(s.path("productId").asText(), text(s, "name"), text(s, "sellerId"), price, cents,
                images, text(s, "city"), text(s, "region"), text(s, "category"), text(s, "categoryPath"),
                text(s, "deliveryEmission"), s.path("localPickup").asBoolean(), s.path("handmade").asBoolean(),
                s.path("ratingAverage").asDouble(), s.path("reviewCount").asInt(), s.path("inStock").asBoolean(false),
                distance);
    }

    private static String text(JsonNode s, String field) {
        JsonNode v = s.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    static List<SearchResult.Bucket> buckets(JsonNode aggs, String name) {
        List<SearchResult.Bucket> out = new ArrayList<>();
        for (JsonNode b : aggs.path(name).path("values").path("buckets")) {
            out.add(new SearchResult.Bucket(b.path("key").asText(), b.path("doc_count").asLong()));
        }
        return out;
    }

    /** @param divisor converts the field unit to the API unit (cents → RON) */
    static List<SearchResult.Range> ranges(JsonNode aggs, String name, double divisor) {
        List<SearchResult.Range> out = new ArrayList<>();
        for (JsonNode b : aggs.path(name).path("values").path("buckets")) {
            Double from = b.has("from") ? b.path("from").asDouble() / divisor : null;
            Double to = b.has("to") ? b.path("to").asDouble() / divisor : null;
            out.add(new SearchResult.Range(b.path("key").asText(), from, to, b.path("doc_count").asLong()));
        }
        return out;
    }

    static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6371.0088 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
