package com.wovely.media.payload;

import java.time.Instant;
import java.util.Map;

/**
 * Where and how to upload: {@code PUT uploadUrl} with exactly these headers and the declared number of bytes,
 * before {@code urlExpiresAt}; then {@code POST /api/media/{id}/confirm} before {@code confirmBy}.
 */
public record UploadTicket(String id, String uploadUrl, String method, Map<String, String> headers,
        Instant urlExpiresAt, Instant confirmBy) {
}
