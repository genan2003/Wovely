package com.wovely.media.payload;

import jakarta.validation.constraints.NotBlank;

/** {@code POST /internal/media/{id}/analyze}: who is searching; only their own photo is analysed (PLAN.md 7.3). */
public record AnalyzeRequest(@NotBlank String ownerId) {
}
