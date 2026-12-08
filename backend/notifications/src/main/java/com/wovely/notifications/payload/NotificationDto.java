package com.wovely.notifications.payload;

import java.time.Instant;

import com.wovely.notifications.models.Notification;

/** An inbox entry as the SPA sees it. */
public record NotificationDto(String id, String type, String title, String body, String link, boolean read,
        Instant createdAt) {

    public static NotificationDto of(Notification n) {
        return new NotificationDto(n.getId(), n.getType().name(), n.getTitle(), n.getBody(), n.getLink(), n.isRead(),
                n.getCreatedAt());
    }
}
