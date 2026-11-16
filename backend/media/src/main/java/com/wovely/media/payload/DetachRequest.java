package com.wovely.media.payload;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/**
 * Media no longer used by {@code attachedTo}. By default it is released and deleted (removed from a listing);
 * with {@code delete: false} it is only released, so the owner can use it again (a listing that failed to save).
 */
public record DetachRequest(@NotEmpty @Size(max = 20) List<@NotBlank String> ids, @NotBlank String attachedTo,
        Boolean delete) {

    public boolean deleteAfter() {
        return !Boolean.FALSE.equals(delete);
    }
}
