package com.wovely.common.events;

import java.time.Instant;

/**
 * An admin gave a user a strike or changed their account status (PLAN.md 8.3). {@code suspendedUntil} is set only for
 * a suspension. Published by core.
 */
public record PenaltyApplied(String eventId, String userId, String action, String accountStatus, int strikes,
        Instant suspendedUntil, Instant occurredAt) {

    public static final String EXCHANGE = OrderStatusChanged.EXCHANGE;
    public static final String ROUTING_KEY = "user.penalty-applied";
}
