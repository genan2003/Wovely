package com.wovely.media.services;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import com.wovely.common.web.InternalHttpClientConfig;
import com.wovely.media.config.AnalysisProperties;

/**
 * Calls the vision sidecar ({@code POST /internal/embed}, internal API key) for a CLIP embedding (PLAN.md 7.3).
 * Never throws: an empty result means "not now", and the caller keeps the pHash and retries later.
 */
@Component
public class VisionClient {

    private static final Logger log = LoggerFactory.getLogger(VisionClient.class);

    /** The sidecar's answer. */
    public record Embedding(String model, int dimensions, List<Float> embedding) {
    }

    private final RestTemplate rest;
    private final String url;

    public VisionClient(AnalysisProperties props, @Value("${wovely.internal.apiKey:}") String apiKey) {
        this.rest = InternalHttpClientConfig.internalClient(apiKey, 2_000, props.timeout().toMillis());
        this.url = props.visionUrl() + "/internal/embed";
    }

    public Optional<Embedding> embed(byte[] image, String contentType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(contentType));
        try {
            Embedding e = rest.postForObject(url, new HttpEntity<>(image, headers), Embedding.class);
            if (e == null || e.embedding() == null || e.embedding().isEmpty() || e.model() == null) {
                log.warn("Vision returned no embedding");
                return Optional.empty();
            }
            return Optional.of(e);
        } catch (RestClientException e) {
            log.warn("Vision unavailable: {}", e.getMessage());
            return Optional.empty();
        }
    }
}
