package com.wovely.media.payload;

import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

/** A media item; {@code urls} (thumb, card, full) only once it is READY. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MediaResponse(String id, String ownerId, String purpose, String status, String contentType,
        Long sizeBytes, Integer width, Integer height, String rejectionReason, Instant createdAt,
        Map<String, String> urls) {
}
