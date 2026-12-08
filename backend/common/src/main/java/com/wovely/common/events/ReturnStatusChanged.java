package com.wovely.common.events;

import java.time.Instant;

/** A return request was opened ({@code from == null}) or moved to a new status (PLAN.md 8.3). Published by core. */
public record ReturnStatusChanged(String eventId, String returnId, String orderId, String orderNumber, String buyerId,
        String sellerId, String from, String to, String actorId, Instant occurredAt) {

    public static final String EXCHANGE = OrderStatusChanged.EXCHANGE;
    public static final String ROUTING_KEY = "return.status-changed";
}
