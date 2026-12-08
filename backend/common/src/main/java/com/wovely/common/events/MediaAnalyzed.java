package com.wovely.common.events;

import java.time.Instant;

/**
 * Published by media when a photo's similarity features (pHash and, when vision answered, the CLIP embedding) are
 * stored (PLAN.md 7.3, ADR 0008). Only for photos attached to something ({@code attachedTo}, e.g.
 * {@code listing:<id>}); search then fetches the features from {@code POST /internal/media/features}. Features never
 * change for a photo once computed, so duplicates are harmless. Message id {@code <mediaId>:analyzed:<hasEmbedding>}.
 */
public record MediaAnalyzed(String mediaId, String ownerId, String attachedTo, boolean hasEmbedding,
        Instant occurredAt) {

    public static final String EXCHANGE = MediaReady.EXCHANGE;
    public static final String ROUTING_KEY = "media.analyzed";
}
