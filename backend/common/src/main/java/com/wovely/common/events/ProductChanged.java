package com.wovely.common.events;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * State-transfer event published by products through its outbox (PLAN.md 8.2, ADR 0007): the listing as buyers see it
 * now, whatever changed. {@code version} grows with every write of the listing (and every new review of it), so a
 * consumer keeps an event only if it is newer than what it holds; duplicates and out-of-order delivery are harmless.
 *
 * <p>Stock is not part of it: inventory owns stock and publishes {@link StockChanged} (ADR 0001). Only
 * {@code status = APPROVED} listings are for sale; any other status (PENDING, REJECTED, NEEDS_CHANGES, ARCHIVED) means
 * "hide it", and a consumer must keep the version rather than drop the record, or a late older event would bring it
 * back.
 *
 * @param listedAt      when the listing was created (from its ObjectId)
 * @param ratingAverage average review rating, 0 without reviews
 * @param photoIds      media ids of every photo, cover first; search indexes them for "find by photo" (PLAN.md 7.3)
 */
public record ProductChanged(String productId, String sellerId, long version, String status, String name,
        String description, String category, String categoryPath, List<String> materials, String city, String region,
        Double latitude, Double longitude, String deliveryEmission, boolean localPickup, boolean handmade,
        long priceCents, Cover cover, double ratingAverage, int reviewCount, Instant listedAt, Instant occurredAt,
        List<String> photoIds) {

    public ProductChanged {
        photoIds = photoIds == null ? List.of() : List.copyOf(photoIds);
    }

    /** Before PLAN.md 7.3 events had no photo list: the cover is the only photo known. */
    public ProductChanged(String productId, String sellerId, long version, String status, String name,
            String description, String category, String categoryPath, List<String> materials, String city,
            String region, Double latitude, Double longitude, String deliveryEmission, boolean localPickup,
            boolean handmade, long priceCents, Cover cover, double ratingAverage, int reviewCount, Instant listedAt,
            Instant occurredAt) {
        this(productId, sellerId, version, status, name, description, category, categoryPath, materials, city, region,
                latitude, longitude, deliveryEmission, localPickup, handmade, priceCents, cover, ratingAverage,
                reviewCount, listedAt, occurredAt, cover == null || cover.mediaId() == null ? List.of() : List.of(cover.mediaId()));
    }

    /** Topic exchange owned by products. */
    public static final String EXCHANGE = "wovely.products";
    public static final String ROUTING_KEY = "product.changed";

    /** The cover photo, with the signed renditions copied from the listing (PLAN.md 7.2). */
    public record Cover(String mediaId, String alt, int width, int height, Map<String, String> urls) {
    }

    public boolean forSale() {
        return "APPROVED".equals(status);
    }
}
