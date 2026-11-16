package com.wovely.common.events;

import java.time.Instant;

/**
 * Published by the media service once an upload has been validated, stripped of metadata and stored
 * (PLAN.md 8.1). Consumers (listings, reviews in 7.2) may attach the media from then on. At-least-once
 * delivery with message id {@code <mediaId>:ready}; the event is immutable, so duplicates are harmless.
 */
public record MediaReady(String mediaId, String ownerId, String purpose, String contentType, int width, int height,
        long sizeBytes, Instant occurredAt) {

    /** Topic exchange owned by the media service. */
    public static final String EXCHANGE = "wovely.media";
    public static final String ROUTING_KEY = "media.ready";
}
