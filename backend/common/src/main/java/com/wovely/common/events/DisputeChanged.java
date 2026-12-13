package com.wovely.common.events;

import java.time.Instant;

/**
 * Something happened in the dispute about an order (PLAN.md 9.2). Published by core from the order's outbox, so it exists
 * exactly if the change was saved. Ids only: what people wrote stays in the dispute.
 *
 * @param state       the dispute's state after the change
 * @param respondBy   the seller's deadline, for {@link Kind#OPENED}
 * @param refundCents what the buyer got back, once it ended with a refund
 */
public record DisputeChanged(String eventId, String orderId, String orderNumber, String buyerId, String sellerId, Kind kind,
        String state, String actorRole, String actorId, Instant respondBy, Long refundCents, Instant occurredAt) {

    public enum Kind {
        OPENED,
        /** Put on hold by an admin. */
        HELD,
        CONTESTED,
        /** The seller didn't answer in time. */
        ESCALATED,
        /** At most one per author and hour. */
        MESSAGE,
        SELLER_REFUNDED, WITHDRAWN, DECIDED
    }

    public static final String EXCHANGE = OrderStatusChanged.EXCHANGE;
    public static final String ROUTING_KEY = "order.dispute-changed";
}
