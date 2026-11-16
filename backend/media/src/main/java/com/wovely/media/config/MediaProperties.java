package com.wovely.media.config;

import java.time.Duration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Media service settings (PLAN.md 8.1). Secrets come from the environment; the service fails fast without them.
 *
 * @param bucket          the one bucket every object lives in ({@code incoming/<id>} until confirmed, then {@code media/<id>.<ext>})
 * @param maxUploadBytes  upper bound for one file, enforced by the signed Content-Length and again on confirm
 * @param uploadUrlTtl    how long a pre-signed PUT URL stays valid
 * @param pendingTtl      how long an upload may stay unconfirmed before it is deleted
 * @param maxPendingPerUser unconfirmed uploads one user may hold at once
 */
@Validated
@ConfigurationProperties("media")
public record MediaProperties(
        @NotBlank String bucket,
        @Positive long maxUploadBytes,
        Duration uploadUrlTtl,
        Duration pendingTtl,
        @Positive int maxPendingPerUser,
        @Valid Image image,
        @Valid S3 s3,
        @Valid Imgproxy imgproxy) {

    /** Accepted images: bounds checked from the header before the pixels are decoded (decompression bombs). */
    public record Image(@Positive int minSide, @Positive int maxSide, @Positive long maxPixels, float jpegQuality) {
    }

    /**
     * @param endpoint       how this service reaches the store (inside the compose network)
     * @param publicEndpoint origin the browser uploads to; nginx forwards {@code /<bucket>/} there unchanged, so the
     *                       signed Host and path stay valid
     */
    public record S3(@NotBlank String endpoint, @NotBlank String publicEndpoint, @NotBlank String region,
            @NotBlank String accessKey, @NotBlank String secretKey) {
    }

    /** @param key, salt hex, shared with imgproxy; {@code pathPrefix} is where nginx serves it (same origin). */
    public record Imgproxy(@NotBlank String key, @NotBlank String salt, @NotBlank String pathPrefix) {
    }
}
