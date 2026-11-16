package com.wovely.media.payload;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import com.wovely.media.models.EMediaPurpose;

/** What the browser is about to upload. The size and type are bound into the signed URL. */
public record CreateUploadRequest(@NotNull EMediaPurpose purpose, @NotBlank String contentType,
        @NotNull @Positive Long sizeBytes) {
}
