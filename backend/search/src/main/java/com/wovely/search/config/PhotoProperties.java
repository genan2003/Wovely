package com.wovely.search.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * "Find my listing by photo" (PLAN.md 7.3, ADR 0008).
 *
 * @param index            the photos index (one document per listing photo); not alias-swapped, updated in place
 * @param mediaUrl         media's {@code /internal/media} base URL (features, analyze)
 * @param dimensions       embedding size of the vision model (ViT-B/32: 512)
 * @param maxPhashDistance pHash fallback: at most this many differing bits counts as the same picture
 * @param matches          how many listings a lookup returns
 */
@ConfigurationProperties("search.photos")
public record PhotoProperties(String index, String mediaUrl, int dimensions, int maxPhashDistance, int matches) {

    public PhotoProperties {
        index = index == null || index.isBlank() ? "wovely-photos" : index;
        mediaUrl = mediaUrl == null || mediaUrl.isBlank() ? "http://localhost:8084/internal/media" : mediaUrl.replaceAll("/+$", "");
        dimensions = dimensions <= 0 ? 512 : dimensions;
        maxPhashDistance = maxPhashDistance <= 0 ? 12 : maxPhashDistance;
        matches = matches <= 0 ? 5 : matches;
    }
}
