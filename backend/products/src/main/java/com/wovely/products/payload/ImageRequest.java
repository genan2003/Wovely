package com.wovely.products.payload;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** One uploaded photo to show, by media id, with the alt text screen readers read (PLAN.md 7.2). */
public record ImageRequest(
        @NotBlank(message = "mediaId is required") @Size(max = 64) String mediaId,
        @NotBlank(message = "every photo needs a description (alt text)") @Size(max = 200) String alt) {
}
