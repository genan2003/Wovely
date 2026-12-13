package com.wovely.common.events;

import java.time.Instant;

/**
 * Core tells payments what an order's money should do next (PLAN.md 8.4). Unlike the other messages this is an
 * instruction with one receiver. It is stored in the order by the same save as the status that causes it, so it can't be
 * lost, and delivered at least once: payments applies each {@code operationKey} once.
 *
 * @param amountCents only for {@link Action#REFUND_AMOUNT}
 */
public record SettlementRequested(String eventId, String operationKey, String orderId, Action action, Long amountCents,
        Instant occurredAt) {

    public enum Action {
        /** Pay the seller what is still held. */
        RELEASE,
        /** Give the buyer back everything not refunded yet. */
        REFUND_ALL,
        /** Give the buyer back {@code amountCents}, at most what is left. */
        REFUND_AMOUNT
    }

    public static final String EXCHANGE = OrderStatusChanged.EXCHANGE;
    public static final String ROUTING_KEY = "order.settlement-requested";
}
