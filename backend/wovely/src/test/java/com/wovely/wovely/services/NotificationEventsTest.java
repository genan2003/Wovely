package com.wovely.wovely.services;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.wovely.common.events.OrderStatusChanged;
import com.wovely.common.events.outbox.OutboxEvent;
import com.wovely.wovely.models.EOrderStatus;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.OrderStatusChange;
import com.wovely.wovely.support.Orders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PLAN.md 8.3 — every status change of an order leaves an OrderStatusChanged in the same document. */
public class NotificationEventsTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    public static JsonNode payload(OutboxEvent e) {
        return JSON.readTree(e.payload());
    }

    @Test
    void statusChangeAddsAnEventWithFromToAndActor() {
        Order order = Orders.order("o-1", "buyer-1", "seller-1", EOrderStatus.PROCESSING);
        order.setOrderNumber("ORD-1");

        order.recordStatusChange(new OrderStatusChange(EOrderStatus.PROCESSING, EOrderStatus.SHIPPED, new Date(),
                "SELLER", "seller-1", "Packed"));

        List<OutboxEvent> outbox = order.getOutbox();
        assertThat(outbox).hasSize(1);
        OutboxEvent e = outbox.get(0);
        assertThat(e.exchange()).isEqualTo(OrderStatusChanged.EXCHANGE);
        assertThat(e.routingKey()).isEqualTo(OrderStatusChanged.ROUTING_KEY);
        JsonNode p = payload(e);
        assertThat(p.path("eventId").asString()).isEqualTo(e.eventId());
        assertThat(p.path("orderId").asString()).isEqualTo("o-1");
        assertThat(p.path("orderNumber").asString()).isEqualTo("ORD-1");
        assertThat(p.path("buyerId").asString()).isEqualTo("buyer-1");
        assertThat(p.path("sellerId").asString()).isEqualTo("seller-1");
        assertThat(p.path("from").asString()).isEqualTo("PROCESSING");
        assertThat(p.path("to").asString()).isEqualTo("SHIPPED");
        assertThat(p.path("actorRole").asString()).isEqualTo("SELLER");
        assertThat(p.path("actorId").asString()).isEqualTo("seller-1");
        assertThat(p.path("reason").asString()).isEqualTo("Packed");
    }

    @Test
    void aNewOrderGetsItsIdBeforeTheSaveSoTheEventCanNameIt() {
        Order order = new Order();
        order.setBuyerId("buyer-1");
        order.setSellerId("seller-1");

        order.recordStatusChange(new OrderStatusChange(null, EOrderStatus.PENDING, new Date(), "BUYER", "buyer-1",
                null));

        assertThat(order.getId()).isNotBlank();
        JsonNode p = payload(order.getOutbox().get(0));
        assertThat(p.path("orderId").asString()).isEqualTo(order.getId());
        assertThat(p.path("from").isNull()).isTrue();
        assertThat(p.path("to").asString()).isEqualTo("PENDING");
    }

    @Test
    void everyEventHasItsOwnId() {
        Order order = Orders.order("o-1", "buyer-1", "seller-1", EOrderStatus.PENDING);
        order.recordStatusChange(new OrderStatusChange(EOrderStatus.PENDING, EOrderStatus.CONFIRMED, new Date(),
                "SELLER", "seller-1", null));
        order.recordStatusChange(new OrderStatusChange(EOrderStatus.CONFIRMED, EOrderStatus.PROCESSING, new Date(),
                "SELLER", "seller-1", null));

        assertThat(order.getOutbox()).extracting(OutboxEvent::eventId).doesNotHaveDuplicates().hasSize(2);
    }
}
