package com.wovely.notifications.services;

import java.util.List;

import com.wovely.notifications.models.ENotificationType;

/**
 * One notification to deliver: to whom, what kind, which text ({@code templateKey} in {@code i18n/notifications_*})
 * with its positional {@code args}, and the SPA path it opens.
 */
public record Outgoing(String userId, ENotificationType type, String templateKey, List<String> args, String link) {

    public Outgoing {
        args = args == null ? List.of() : args.stream().map(a -> a == null ? "" : a).toList();
    }
}
