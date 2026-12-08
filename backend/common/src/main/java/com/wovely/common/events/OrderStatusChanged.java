package com.wovely.common.events;

import java.time.Instant;

/**
 * An order moved from one status to another (PLAN.md 8.3). Published by core through the order document's outbox in
 * the same write as the change ({@code OrderService#transition}); {@code from} is {@code null} for a new order.
 * {@code actorId} is who made the change ({@code "system"} for jobs), so consumers can skip notifying the actor.
 * Carries ids only: consumers look up anything personal (email) themselves.
 */
public record OrderStatusChanged(String eventId, String orderId, String orderNumber, String buyerId, String sellerId,
        String from, String to, String actorRole, String actorId, String reason, Instant occurredAt) {

    /** Topic exchange owned by core (orders, returns, accounts, chat). */
    public static final String EXCHANGE = "wovely.core";
    public static final String ROUTING_KEY = "order.status-changed";
}
