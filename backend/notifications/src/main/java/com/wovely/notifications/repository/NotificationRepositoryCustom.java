package com.wovely.notifications.repository;

import java.time.Instant;
import java.util.List;

import com.wovely.notifications.models.Notification;

public interface NotificationRepositoryCustom {

    /** Unread chat entries created before {@code before} that no digest has carried yet (oldest first, at most 1000). */
    List<Notification> findDigestCandidates(Instant before);

    void markDigested(List<String> ids, Instant at);
}
