package com.wovely.media.services;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.wovely.common.error.ApiException;
import com.wovely.media.config.MediaProperties;

/**
 * Downloads an image for the one-off migration of listing photos hosted elsewhere (PLAN.md 7.2). Fetching URLs on
 * the server is an SSRF risk, so: https only, the host must be on {@code media.import.allowed-hosts} (exact match),
 * redirects are not followed (they could point anywhere), short timeouts, and at most {@code max-upload-bytes}.
 * What comes back still goes through {@link ImageSanitizer} like any upload.
 */
@Component
public class ImageFetcher {

    private final Set<String> allowedHosts;
    private final long maxBytes;
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public ImageFetcher(MediaProperties props, @Value("${media.import.allowed-hosts:}") String allowedHosts) {
        this.maxBytes = props.maxUploadBytes();
        this.allowedHosts = java.util.Arrays.stream(allowedHosts.split(","))
                .map(h -> h.trim().toLowerCase(Locale.ROOT)).filter(h -> !h.isEmpty()).collect(Collectors.toSet());
    }

    public byte[] fetch(String sourceUrl) {
        URI uri = allowed(sourceUrl);
        try {
            HttpResponse<InputStream> response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                    .header("Accept", "image/jpeg,image/png,image/webp").GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    throw ApiException.badRequest("The source answered " + response.statusCode());
                }
                byte[] bytes = body.readNBytes((int) maxBytes + 1);
                if (bytes.length > maxBytes) {
                    throw new ApiException(MediaService.UNPROCESSABLE, "The source image is larger than the upload limit");
                }
                return bytes;
            }
        } catch (IOException e) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY, "The source could not be fetched");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY, "Interrupted while fetching the source");
        }
    }

    URI allowed(String sourceUrl) {
        URI uri;
        try {
            uri = URI.create(sourceUrl.trim());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("Not a valid URL");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443) || !allowedHosts.contains(host)) {
            throw ApiException.badRequest("Images can only be imported over https from: "
                    + String.join(", ", allowedHosts.stream().sorted().toList()));
        }
        return uri;
    }
}
