package com.wovely.search.index;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wovely.search.config.SearchProperties;

/**
 * Thin JSON client for the OpenSearch REST API (ADR 0007): the query DSL is JSON, so the service builds JSON
 * directly instead of carrying a typed client with its own Jackson and HTTP stack. Errors become
 * {@link OpenSearchException} with the status and OpenSearch's error type.
 */
@Component
public class OpenSearchHttp {

    public static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http;
    private final String baseUrl;
    private final Duration timeout;

    public OpenSearchHttp(SearchProperties props) {
        this.baseUrl = props.opensearchUrl().replaceAll("/+$", "");
        this.timeout = props.requestTimeout();
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    public JsonNode get(String path) {
        return send("GET", path, null, "application/json");
    }

    public JsonNode post(String path, Object body) {
        return send("POST", path, body, "application/json");
    }

    public JsonNode put(String path, Object body) {
        return send("PUT", path, body, "application/json");
    }

    public JsonNode delete(String path) {
        return send("DELETE", path, null, "application/json");
    }

    /** Bulk API: newline-delimited JSON, already serialised. */
    public JsonNode bulk(String ndjson) {
        return send("POST", "/_bulk", ndjson, "application/x-ndjson");
    }

    /** True for 2xx, false for 404; anything else throws. */
    public boolean exists(String path) {
        try {
            send("HEAD", path, null, "application/json");
            return true;
        } catch (OpenSearchException e) {
            if (e.status() == 404) {
                return false;
            }
            throw e;
        }
    }

    JsonNode send(String method, String path, Object body, String contentType) {
        String payload;
        try {
            payload = body == null ? null : body instanceof String s ? s : JSON.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Unserialisable OpenSearch request", e);
        }
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(timeout)
                .header("Accept", "application/json");
        if (payload == null) {
            req.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            req.header("Content-Type", contentType).method(method,
                    HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        }
        HttpResponse<String> res;
        try {
            res = http.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new OpenSearchException(503, "unavailable", "OpenSearch unreachable: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OpenSearchException(503, "interrupted", "Interrupted while calling OpenSearch");
        }
        JsonNode json = parse(res.body());
        if (res.statusCode() >= 300) {
            String type = json.path("error").path("type").asText(json.path("error").asText("error"));
            String reason = json.path("error").path("reason").asText(res.body());
            throw new OpenSearchException(res.statusCode(), type, reason);
        }
        return json;
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return JSON.createObjectNode();
        }
        try {
            return JSON.readTree(body);
        } catch (JsonProcessingException e) {
            return JSON.createObjectNode().put("raw", body);
        }
    }

    /** A non-2xx answer (or no answer: status 503). */
    public static class OpenSearchException extends RuntimeException {
        private final int status;
        private final String type;

        public OpenSearchException(int status, String type, String reason) {
            super(status + " " + type + ": " + reason);
            this.status = status;
            this.type = type;
        }

        public int status() {
            return status;
        }

        public String type() {
            return type;
        }

        public boolean indexMissing() {
            return status == 404 && "index_not_found_exception".equals(type);
        }
    }
}
