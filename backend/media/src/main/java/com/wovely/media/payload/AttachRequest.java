package com.wovely.media.payload;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import com.wovely.media.models.EMediaPurpose;

/** From another service: "this user attaches these media to {@code attachedTo}" (PLAN.md 7.2). */
public record AttachRequest(@NotBlank String ownerId, @NotNull EMediaPurpose purpose,
        @NotEmpty @Size(max = 20) List<@NotBlank String> ids, @NotBlank @Size(max = 200) String attachedTo) {
}
