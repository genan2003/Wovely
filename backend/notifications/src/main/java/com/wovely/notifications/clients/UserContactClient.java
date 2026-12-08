package com.wovely.notifications.clients;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import com.wovely.notifications.config.NotificationProperties;

/**
 * Where to send a user's email, from core's {@code GET /internal/users/{id}/contact} (service key added by the shared
 * internal client). Events never carry addresses (PLAN.md 8.3). Answers are cached for {@link #TTL}; an unknown user is
 * empty; any other failure is thrown so the caller retries later.
 */
@Component
public class UserContactClient {

    public record Contact(String id, String username, String email, String fullName) {
        public String displayName() {
            return fullName != null && !fullName.isBlank() ? fullName : username;
        }
    }

    static final Duration TTL = Duration.ofMinutes(5);

    private record Cached(Contact contact, Instant until) {
    }

    private final RestTemplate http;
    private final String url;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public UserContactClient(RestTemplate http, NotificationProperties props) {
        this.http = http;
        this.url = props.coreUrl() + "/internal/users/{id}/contact";
    }

    public Optional<Contact> find(String userId) {
        Cached hit = cache.get(userId);
        if (hit != null && hit.until().isAfter(Instant.now())) {
            return Optional.of(hit.contact());
        }
        try {
            Contact c = http.getForObject(url, Contact.class, userId);
            if (c != null) {
                cache.put(userId, new Cached(c, Instant.now().plus(TTL)));
            }
            return Optional.ofNullable(c);
        } catch (HttpClientErrorException.NotFound unknown) {
            return Optional.empty();
        }
    }
}
