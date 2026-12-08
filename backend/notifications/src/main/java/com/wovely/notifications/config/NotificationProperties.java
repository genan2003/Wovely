package com.wovely.notifications.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param publicUrl      SPA origin used to make links in emails absolute
 * @param mailFrom       sender of every email
 * @param coreUrl        core service base URL, for {@code /internal/users/{id}/contact}
 * @param digestInterval how often unread chat is collected into a digest
 * @param digestMinAge   how long a chat message stays unread before it goes into a digest
 */
@ConfigurationProperties("notifications")
public record NotificationProperties(String publicUrl, String mailFrom, String coreUrl, Duration digestInterval,
        Duration digestMinAge) {

    public NotificationProperties {
        publicUrl = publicUrl == null || publicUrl.isBlank() ? "http://localhost:4200" : publicUrl.replaceAll("/+$", "");
        mailFrom = mailFrom == null || mailFrom.isBlank() ? "Wovely <no-reply@wovely.local>" : mailFrom;
        coreUrl = coreUrl == null || coreUrl.isBlank() ? "http://localhost:8081" : coreUrl.replaceAll("/+$", "");
        digestInterval = digestInterval == null ? Duration.ofHours(1) : digestInterval;
        digestMinAge = digestMinAge == null ? Duration.ofMinutes(10) : digestMinAge;
    }
}
