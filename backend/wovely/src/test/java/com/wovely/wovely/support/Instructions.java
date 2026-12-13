package com.wovely.wovely.support;

import java.util.List;

import com.wovely.common.events.SettlementRequested;
import com.wovely.common.events.StockReleaseRequested;
import com.wovely.wovely.models.Order;

import tools.jackson.databind.json.JsonMapper;

/** The money and stock instructions waiting in an order's outbox (PLAN.md 8.4). */
public final class Instructions {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Instructions() {
    }

    public static List<SettlementRequested> money(Order order) {
        return of(order, SettlementRequested.class);
    }

    public static List<StockReleaseRequested> stock(Order order) {
        return of(order, StockReleaseRequested.class);
    }

    private static <T> List<T> of(Order order, Class<T> type) {
        return order.getOutbox().stream().filter(e -> e.type().equals(type.getSimpleName()))
                .map(e -> JSON.readValue(e.payload(), type)).toList();
    }
}
