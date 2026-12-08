package com.wovely.media.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Photo analysis for "find by photo" (PLAN.md 7.3, ADR 0008).
 *
 * @param visionUrl    the vision sidecar's base URL (internal network only)
 * @param timeout      one embedding call; CPU inference takes about a second
 * @param pollMs       how often the analysis job looks for photos without features
 * @param maxAttempts  embedding attempts before a photo keeps its pHash only
 * @param retryBackoff first wait after a failed embedding; doubles per attempt, capped at 64×
 */
@ConfigurationProperties("media.analysis")
public record AnalysisProperties(String visionUrl, Duration timeout, long pollMs, int maxAttempts,
        Duration retryBackoff) {

    public AnalysisProperties {
        visionUrl = visionUrl == null || visionUrl.isBlank() ? "http://localhost:8000" : visionUrl.replaceAll("/+$", "");
        timeout = timeout == null ? Duration.ofSeconds(10) : timeout;
        pollMs = pollMs <= 0 ? 2_000 : pollMs;
        maxAttempts = maxAttempts <= 0 ? 8 : maxAttempts;
        retryBackoff = retryBackoff == null ? Duration.ofSeconds(30) : retryBackoff;
    }
}
