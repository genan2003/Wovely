package com.wovely.common.events;

import java.util.Map;

/**
 * Validated media as other services store it (PLAN.md 8.1 / 7.2). The id is authoritative; the rest is a copy
 * for rendering without calling the media service: {@code urls} are signed, same-origin imgproxy renditions
 * ({@code thumb} 320×320 crop, {@code card} ≤ 640, {@code full} ≤ 1600), so no other service needs the signing key.
 * Obtained from {@code POST /internal/media/attach}, which also proves ownership.
 */
public record MediaRef(String id, String purpose, String contentType, int width, int height, Map<String, String> urls) {
}
