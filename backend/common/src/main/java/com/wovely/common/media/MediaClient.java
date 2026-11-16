package com.wovely.common.media;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wovely.common.error.ApiException;
import com.wovely.common.events.MediaRef;

/**
 * Client for the media service's {@code /internal/media} API (PLAN.md 7.2, ADR 0006), over the shared internal
 * {@link RestTemplate} (service key + correlation id). Media's answers keep their meaning: a 403 for someone
 * else's photo is a 403 here too, with media's message. An unreachable media service is a 503.
 *
 * <p>{@code target} names what the media is attached to, e.g. {@code listing:<productId>}; one media item can be
 * attached to one target, and attached media can't be deleted by its owner until it is detached.
 */
public class MediaClient {

    private static final Logger log = LoggerFactory.getLogger(MediaClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final RestTemplate rest;
    private final String baseUrl;

    public MediaClient(RestTemplate rest, String baseUrl) {
        this.rest = rest;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    /** Proves {@code ownerId} owns ready media uploaded for {@code purpose} and attaches it; all or nothing. */
    public List<MediaRef> attach(String ownerId, String purpose, List<String> ids, String target) {
        if (ids.isEmpty()) {
            return List.of();
        }
        MediaRef[] refs = call(() -> rest.postForObject(baseUrl + "/attach",
                Map.of("ownerId", ownerId, "purpose", purpose, "ids", ids, "attachedTo", target), MediaRef[].class));
        return refs == null ? List.of() : Arrays.asList(refs);
    }

    /** Media removed from {@code target}: released and deleted. Best effort: failures are logged. */
    public void detachAndDelete(List<String> ids, String target) {
        detach(ids, target, true);
    }

    /** Undo of an attach whose save failed: released for reuse, not deleted. Best effort. */
    public void release(List<String> ids, String target) {
        detach(ids, target, false);
    }

    private void detach(List<String> ids, String target, boolean delete) {
        if (ids.isEmpty()) {
            return;
        }
        try {
            call(() -> rest.postForObject(baseUrl + "/detach",
                    Map.of("ids", ids, "attachedTo", target, "delete", delete), Void.class));
        } catch (ApiException e) {
            log.warn("Could not release media {} from {}: {}", ids, target, e.getMessage());
        }
    }

    /** One-off migration of an image hosted elsewhere (allowlisted hosts only, see ADR 0006). */
    public MediaRef importFrom(String ownerId, String purpose, String sourceUrl, String target) {
        MediaRef ref = call(() -> rest.postForObject(baseUrl + "/import",
                Map.of("ownerId", ownerId, "purpose", purpose, "sourceUrl", sourceUrl, "attachedTo", target), MediaRef.class));
        if (ref == null) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "The media service returned no photo");
        }
        return ref;
    }

    private <T> T call(java.util.function.Supplier<T> request) {
        try {
            return request.get();
        } catch (HttpStatusCodeException e) {
            throw new ApiException(HttpStatus.valueOf(e.getStatusCode().value()), message(e));
        } catch (ResourceAccessException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Photos can't be checked right now; try again shortly");
        }
    }

    private static String message(HttpStatusCodeException e) {
        try {
            JsonNode body = JSON.readTree(e.getResponseBodyAsString());
            if (body != null && body.hasNonNull("message")) {
                return body.get("message").asText();
            }
        } catch (Exception ignored) {
            // not JSON: fall through
        }
        return "Media service answered " + e.getStatusCode().value();
    }
}
