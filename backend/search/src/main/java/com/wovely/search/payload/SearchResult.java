package com.wovely.search.payload;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * {@code GET /api/search} response (PLAN.md 8.2): one page of listings plus facet counts for the whole result.
 * Amounts come as decimal RON and as cents, like every other Wovely API (PLAN.md 7.5).
 */
public record SearchResult(long total, int page, int size, String sort, List<Hit> items, Facets facets) {

    /**
     * One listing card. {@code images} holds the cover only (same shape as a listing's images, so the SPA renders it
     * with the same component); {@code distanceKm} is set when the search had {@code near}.
     */
    public record Hit(String id, String name, String sellerId, BigDecimal price, long priceCents,
            List<Map<String, Object>> images, String city, String region, String category, String categoryPath,
            String deliveryEmission, boolean localPickup, boolean handmade, double averageRating, int totalReviews,
            boolean inStock, Double distanceKm) {
    }

    public record Facets(List<Bucket> category, List<Bucket> materials, List<Bucket> deliveryEmission,
            List<Range> price, List<Range> rating) {
    }

    /** A facet value and how many listings have it, given every other active filter. */
    public record Bucket(String value, long count) {
    }

    /** A numeric facet range: {@code from} inclusive, {@code to} exclusive, either may be null (open). */
    public record Range(String key, Double from, Double to, long count) {
    }

    /** {@code GET /api/search/suggest} entry. */
    public record Suggestion(String id, String name) {
    }
}
