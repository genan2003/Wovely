package com.wovely.search.photos;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import com.wovely.common.error.ApiException;
import com.wovely.common.media.MediaFeatures;
import com.wovely.search.config.PhotoProperties;

/** Media's similarity features for photos (PLAN.md 7.3), through the shared internal-key {@link RestTemplate}. */
@Component
public class MediaFeaturesClient {

    static final int BATCH = 500;

    private final RestTemplate rest;
    private final PhotoProperties props;

    public MediaFeaturesClient(RestTemplate rest, PhotoProperties props) {
        this.rest = rest;
        this.props = props;
    }

    /** Features of ready photos; unknown ids are simply absent. Throws when media is unreachable (the caller retries). */
    public List<MediaFeatures> features(List<String> ids) {
        List<MediaFeatures> out = new ArrayList<>();
        for (int from = 0; from < ids.size(); from += BATCH) {
            List<String> batch = ids.subList(from, Math.min(ids.size(), from + BATCH));
            MediaFeatures[] got = rest.postForObject(props.mediaUrl() + "/features", Map.of("ids", batch), MediaFeatures[].class);
            if (got != null) {
                out.addAll(Arrays.asList(got));
            }
        }
        return out;
    }

    /**
     * The caller's own photo, analysed on the spot. Media's 400/403/404/409 come back with the same status and
     * message; media unreachable is a 503.
     */
    public MediaFeatures analyze(String mediaId, String ownerId) {
        try {
            MediaFeatures f = rest.postForObject(props.mediaUrl() + "/{id}/analyze", Map.of("ownerId", ownerId),
                    MediaFeatures.class, mediaId);
            if (f == null) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Photo search is temporarily unavailable");
            }
            return f;
        } catch (HttpClientErrorException e) {
            HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
            String message = switch (e.getStatusCode().value()) {
                case 403 -> "This photo belongs to someone else";
                case 404 -> "Photo not found";
                case 409 -> "This photo isn't ready yet";
                default -> "This photo can't be searched with";
            };
            throw new ApiException(status == null ? HttpStatus.BAD_REQUEST : status, message);
        } catch (RestClientException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Photo search is temporarily unavailable");
        }
    }
}
