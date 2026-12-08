package com.wovely.wovely.clients;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * Asks the notification service to email an account link (PLAN.md 9.1, ADR 0009 amendment). A direct internal call,
 * not an event: the token is usable, so it must never be stored in the outbox or sit in a queue. Failures are thrown;
 * {@code AccountService} logs them (the user can ask for the link again).
 */
@Component
public class AccountMailClient {

    public enum Kind { VERIFY_EMAIL, CHANGE_EMAIL, RESET_PASSWORD }

    private final RestTemplate http;
    private final String url;

    public AccountMailClient(RestTemplate http, @Value("${notifications.internal-url}") String baseUrl) {
        this.http = http;
        this.url = baseUrl.replaceAll("/+$", "") + "/emails/account";
    }

    public void send(String userId, String to, Kind kind, String token) {
        http.postForLocation(url, Map.of("userId", userId, "to", to, "kind", kind.name(), "token", token));
    }
}
