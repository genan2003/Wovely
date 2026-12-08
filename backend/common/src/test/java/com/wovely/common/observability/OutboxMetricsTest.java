package com.wovely.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** PLAN.md 10.1 — outbox lag as two gauges per outbox: how many events wait, and how old the oldest is. */
class OutboxMetricsTest {

    @Test
    void reportsPendingCountAndAgeOfTheOldest() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Instant oldest = Instant.now().minusSeconds(42);
        OutboxMetrics.register(registry, "orders", () -> 3L, () -> oldest);

        assertThat(registry.get("wovely.outbox.pending").tag("outbox", "orders").gauge().value()).isEqualTo(3.0);
        assertThat(registry.get("wovely.outbox.oldest.age").tag("outbox", "orders").gauge().value())
                .isBetween(41.0, 44.0);
    }

    @Test
    void anEmptyOutboxIsZeroOld() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OutboxMetrics.register(registry, "media", () -> 0L, () -> null);
        assertThat(registry.get("wovely.outbox.oldest.age").tag("outbox", "media").gauge().value()).isZero();
    }

    @Test
    void aFailingProbeDoesNotBreakTheScrape() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OutboxMetrics.register(registry, "stock", () -> { throw new IllegalStateException("mongo down"); },
                () -> { throw new IllegalStateException("mongo down"); });
        assertThat(registry.get("wovely.outbox.pending").tag("outbox", "stock").gauge().value()).isNaN();
        assertThat(registry.get("wovely.outbox.oldest.age").tag("outbox", "stock").gauge().value()).isNaN();
    }

    static class Order { }

    @Test
    void anEmbeddedOutboxCountsDocumentsWithEventsAndDatesTheOldestEvent() {
        var mongo = org.mockito.Mockito.mock(org.springframework.data.mongodb.core.MongoTemplate.class);
        Instant at = Instant.now().minusSeconds(90);
        org.mockito.Mockito.when(mongo.getCollectionName(Order.class)).thenReturn("orders");
        org.mockito.Mockito.when(mongo.count(org.mockito.ArgumentMatchers.any(org.springframework.data.mongodb.core.query.Query.class),
                org.mockito.ArgumentMatchers.eq("orders"))).thenReturn(2L);
        org.mockito.Mockito.when(mongo.findOne(org.mockito.ArgumentMatchers.any(org.springframework.data.mongodb.core.query.Query.class),
                org.mockito.ArgumentMatchers.eq(org.bson.Document.class), org.mockito.ArgumentMatchers.eq("orders")))
            .thenReturn(new org.bson.Document("outbox", java.util.List.of(
                new org.bson.Document("occurredAt", java.util.Date.from(at)))));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        OutboxMetrics.embedded(registry, "orders", mongo, Order.class, "outbox");

        assertThat(registry.get("wovely.outbox.pending").tag("outbox", "orders").gauge().value()).isEqualTo(2.0);
        assertThat(registry.get("wovely.outbox.oldest.age").tag("outbox", "orders").gauge().value()).isBetween(89.0, 92.0);
    }

    @Test
    void aFlagOutboxDatesTheOldestByItsTimestampField() {
        var mongo = org.mockito.Mockito.mock(org.springframework.data.mongodb.core.MongoTemplate.class);
        Instant at = Instant.now().minusSeconds(5);
        org.mockito.Mockito.when(mongo.getCollectionName(Order.class)).thenReturn("items");
        org.mockito.Mockito.when(mongo.count(org.mockito.ArgumentMatchers.any(org.springframework.data.mongodb.core.query.Query.class),
                org.mockito.ArgumentMatchers.eq("items"))).thenReturn(7L);
        org.mockito.Mockito.when(mongo.findOne(org.mockito.ArgumentMatchers.any(org.springframework.data.mongodb.core.query.Query.class),
                org.mockito.ArgumentMatchers.eq(org.bson.Document.class), org.mockito.ArgumentMatchers.eq("items")))
            .thenReturn(new org.bson.Document("updatedAt", java.util.Date.from(at)));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        OutboxMetrics.flag(registry, "stock", mongo, Order.class, "outboxPending", "updatedAt");

        assertThat(registry.get("wovely.outbox.pending").tag("outbox", "stock").gauge().value()).isEqualTo(7.0);
        assertThat(registry.get("wovely.outbox.oldest.age").tag("outbox", "stock").gauge().value()).isBetween(4.0, 7.0);
    }
}
