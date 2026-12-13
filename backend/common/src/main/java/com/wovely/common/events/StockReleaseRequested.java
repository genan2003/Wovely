package com.wovely.common.events;

import java.time.Instant;
import java.util.List;

/**
 * Core tells inventory to take back the stock of a cancelled or returned order (PLAN.md 8.4). An instruction like
 * {@link SettlementRequested}: stored with the order, delivered at least once, applied once per line.
 */
public record StockReleaseRequested(String eventId, String operationId, String sellerId, List<Line> lines,
        Instant occurredAt) {

    public record Line(String productId, int quantity) {
    }

    public static final String EXCHANGE = OrderStatusChanged.EXCHANGE;
    public static final String ROUTING_KEY = "order.stock-release-requested";
}
