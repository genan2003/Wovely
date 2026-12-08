package com.wovely.media.payload;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** {@code POST /internal/media/features}: up to 500 photo ids (PLAN.md 7.3). */
public record FeaturesRequest(@NotNull @Size(max = 500) List<@NotBlank String> ids) {
}
