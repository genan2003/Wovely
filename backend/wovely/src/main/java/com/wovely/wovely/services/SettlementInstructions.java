package com.wovely.wovely.services;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.wovely.common.events.SettlementRequested;
import com.wovely.common.events.SettlementRequested.Action;
import com.wovely.common.events.StockReleaseRequested;
import com.wovely.common.events.outbox.OutboxEvent;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderItem;

/**
 * What should happen to an order's money and stock, written into the order's own outbox (PLAN.md 8.4). Nothing is called
 * here: the instruction is stored by the same save as the status that causes it, so if that save fails nothing happens,
 * and if it succeeds the instruction can't get lost. Each has a key that payments and inventory carry out once.
 */
final class SettlementInstructions {

    private SettlementInstructions() {
    }

    /** Cancelled or refunded: the buyer gets back everything they haven't got back yet. */
    static void refundAll(Order order) {
        settle(order, "refund:" + order.getId(), Action.REFUND_ALL, null);
    }

    /** A return was accepted: the buyer gets back its items. */
    static void refundReturn(Order order, String returnId, long cents) {
        if (cents > 0) {
            settle(order, "return:" + returnId, Action.REFUND_AMOUNT, cents);
        }
    }

    /** A dispute was split: the buyer gets {@code cents}; {@link #release} gives the seller the rest. */
    static void refundDispute(Order order, long cents) {
        settle(order, "dispute:" + order.getId(), Action.REFUND_AMOUNT, cents);
    }

    /** Completed: the seller gets what is still held. */
    static void release(Order order) {
        settle(order, "release:" + order.getId(), Action.RELEASE, null);
    }

    /** The goods never left, or came back: they are for sale again. */
    static void releaseStock(Order order, String operationId, Collection<OrderItem> items) {
        Map<String, Integer> quantities = new LinkedHashMap<>();
        for (OrderItem item : items) {
            if (item.getProductId() != null && item.getQuantity() != null && item.getQuantity() > 0) {
                quantities.merge(item.getProductId(), item.getQuantity(), Math::addExact);
            }
        }
        if (quantities.isEmpty()) {
            return;
        }
        List<StockReleaseRequested.Line> lines = quantities.entrySet().stream()
                .map(e -> new StockReleaseRequested.Line(e.getKey(), e.getValue())).toList();
        String eventId = UUID.randomUUID().toString();
        order.getOutbox().add(OutboxEvent.of(StockReleaseRequested.EXCHANGE, StockReleaseRequested.ROUTING_KEY, eventId,
                new StockReleaseRequested(eventId, operationId, order.getSellerId(), lines, Instant.now())));
    }

    private static void settle(Order order, String key, Action action, Long cents) {
        if (order.getPaidCents() == null) {
            return; // not paid through the wallet: manual sales and orders from before it existed
        }
        String eventId = UUID.randomUUID().toString();
        order.getOutbox().add(OutboxEvent.of(SettlementRequested.EXCHANGE, SettlementRequested.ROUTING_KEY, eventId,
                new SettlementRequested(eventId, key, order.getId(), action, cents, Instant.now())));
    }
}
