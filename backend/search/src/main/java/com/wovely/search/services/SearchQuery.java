package com.wovely.search.services;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.wovely.common.error.ApiException;
import com.wovely.common.money.Money;

/**
 * A validated catalog search (PLAN.md 8.2). Facet filters (category, materials, delivery emission, price, rating) are
 * applied after the facet counts are taken, so each facet still shows its other values; the rest narrow everything.
 *
 * @param emission the dirtiest acceptable delivery: ZERO = zero-emission only, LOW = zero or low (as in products)
 * @param minCents lower price bound in cents, inclusive; null = none
 * @param maxCents upper price bound in cents, inclusive; null = none
 */
public record SearchQuery(String q, List<String> categories, String categoryPath, List<String> materials,
        String emission, Long minCents, Long maxCents, Double minRating, boolean handmade, boolean localPickup,
        boolean inStock, String city, GeoPoint near, Double radiusKm, Sort sort, int page, int size) {

    public static final int MAX_SIZE = 100;
    public static final int DEFAULT_SIZE = 24;
    public static final int MAX_QUERY_LENGTH = 200;
    /** Deep paging is what the facets are for; also keeps OpenSearch's result window bounded. */
    public static final int MAX_PAGE = 100;

    public enum Sort {
        RELEVANCE, NEWEST, PRICE_ASC, PRICE_DESC, RATING, DISTANCE;

        static Sort parse(String s) {
            try {
                return Sort.valueOf(s.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("sort must be one of relevance, newest, price_asc, price_desc, rating, distance");
            }
        }
    }

    public record GeoPoint(double lat, double lon) {
        static GeoPoint parse(String s) {
            String[] parts = s.split(",");
            if (parts.length != 2) {
                throw ApiException.badRequest("near must be lat,lon");
            }
            double lat;
            double lon;
            try {
                lat = Double.parseDouble(parts[0].trim());
                lon = Double.parseDouble(parts[1].trim());
            } catch (NumberFormatException e) {
                throw ApiException.badRequest("near must be lat,lon");
            }
            if (lat < -90 || lat > 90 || lon < -180 || lon > 180 || Double.isNaN(lat) || Double.isNaN(lon)) {
                throw ApiException.badRequest("near is outside the map");
            }
            return new GeoPoint(lat, lon);
        }
    }

    private static final Set<String> EMISSIONS = Set.of("ZERO", "LOW", "STANDARD");

    /** Builds and validates a query from request parameters (all optional). */
    public static SearchQuery of(String q, List<String> categories, String categoryPath, List<String> materials,
            String emission, BigDecimal minPrice, BigDecimal maxPrice, Double minRating, Boolean handmade,
            Boolean localPickup, Boolean inStock, String city, String near, Double radiusKm, String sort, Integer page,
            Integer size) {
        String text = blankToNull(q);
        if (text != null && text.length() > MAX_QUERY_LENGTH) {
            throw ApiException.badRequest("q is longer than " + MAX_QUERY_LENGTH + " characters");
        }
        String level = blankToNull(emission);
        if (level != null) {
            level = level.toUpperCase(Locale.ROOT);
            if (!EMISSIONS.contains(level)) {
                throw ApiException.badRequest("deliveryEmission must be ZERO, LOW or STANDARD");
            }
            if ("STANDARD".equals(level)) {
                level = null; // the dirtiest level is no filter at all
            }
        }
        Long min = cents("minPrice", minPrice);
        Long max = cents("maxPrice", maxPrice);
        if (min != null && max != null && min > max) {
            throw ApiException.badRequest("minPrice is above maxPrice");
        }
        if (minRating != null && (minRating < 0 || minRating > 5)) {
            throw ApiException.badRequest("minRating must be between 0 and 5");
        }
        GeoPoint point = blankToNull(near) == null ? null : GeoPoint.parse(near);
        if (radiusKm != null) {
            if (point == null) {
                throw ApiException.badRequest("radiusKm needs near=lat,lon");
            }
            if (radiusKm <= 0 || radiusKm > 1000) {
                throw ApiException.badRequest("radiusKm must be between 0 and 1000");
            }
        }
        Sort order = blankToNull(sort) == null ? null : Sort.parse(sort);
        if (order == Sort.DISTANCE && point == null) {
            throw ApiException.badRequest("sort=distance needs near=lat,lon");
        }
        if (order == null) {
            order = text != null ? Sort.RELEVANCE : point != null ? Sort.DISTANCE : Sort.NEWEST;
        }
        int p = page == null ? 0 : page;
        if (p < 0 || p > MAX_PAGE) {
            throw ApiException.badRequest("page must be between 0 and " + MAX_PAGE);
        }
        int s = size == null ? DEFAULT_SIZE : size;
        if (s < 1 || s > MAX_SIZE) {
            throw ApiException.badRequest("size must be between 1 and " + MAX_SIZE);
        }
        return new SearchQuery(text, clean(categories), blankToNull(categoryPath), clean(materials), level, min, max,
                minRating, Boolean.TRUE.equals(handmade), Boolean.TRUE.equals(localPickup), Boolean.TRUE.equals(inStock),
                blankToNull(city), point, radiusKm, order, p, s);
    }

    /** Delivery levels allowed by {@link #emission()}. */
    public List<String> emissionLevels() {
        return "ZERO".equals(emission) ? List.of("ZERO") : "LOW".equals(emission) ? List.of("ZERO", "LOW") : List.of();
    }

    private static Long cents(String name, BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        if (amount.signum() < 0) {
            throw ApiException.badRequest(name + " must not be negative");
        }
        return Money.legacyCents(amount); // a filter bound, so rounding (half up) is fine
    }

    private static List<String> clean(List<String> values) {
        return values == null ? List.of()
                : values.stream().map(SearchQuery::blankToNull).filter(v -> v != null).distinct().limit(20).toList();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
