package com.wovely.common.events;

import java.time.Instant;

/** An admin decided on a listing: APPROVED, REJECTED or NEEDS_CHANGES (PLAN.md 8.3). Published by products. */
public record ListingModerated(String eventId, String productId, String productName, String sellerId, String status,
        String reason, Instant occurredAt) {

    public static final String EXCHANGE = ProductChanged.EXCHANGE;
    public static final String ROUTING_KEY = "listing.moderated";
}
