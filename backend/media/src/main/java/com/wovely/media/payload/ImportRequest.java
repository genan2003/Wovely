package com.wovely.media.payload;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import com.wovely.media.models.EMediaPurpose;

/** Migration only: fetch an image from an allowlisted host and attach it (PLAN.md 7.2, ADR 0006). */
public record ImportRequest(@NotBlank String ownerId, @NotNull EMediaPurpose purpose,
        @NotBlank @Size(max = 2048) String sourceUrl, @NotBlank @Size(max = 200) String attachedTo) {
}
