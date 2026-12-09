package com.wovely.common.events.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitOperations;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;

import com.wovely.common.events.OrderStatusChanged;

class EmbeddedOutboxRelayTest {

    static class Order { }

    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final RabbitOperations ops = mock(RabbitOperations.class);
    private final List<Message> sent = new ArrayList<>();
    private EmbeddedOutboxRelay relay;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(mongo.getCollectionName(Order.class)).thenReturn("orders");
        when(rabbit.invoke(any())).thenAnswer(inv -> ((RabbitOperations.OperationsCallback<Object>) inv.getArgument(0))
                .doInRabbit(ops));
        org.mockito.Mockito.doAnswer(inv -> sent.add(inv.getArgument(2))).when(ops)
                .send(anyString(), anyString(), any(Message.class));
        relay = new EmbeddedOutboxRelay(mongo, rabbit);
    }

    private static OutboxEvent event(String id) {
        return OutboxEvent.of(OrderStatusChanged.EXCHANGE, OrderStatusChanged.ROUTING_KEY, id,
                new OrderStatusChanged(id, "o-1", "WOV-1", "b-1", "s-1", "PROCESSING", "SHIPPED", "SELLER", "s-1",
                        null, Instant.parse("2026-12-01T10:00:00Z")));
    }

    private static Document asStored(OutboxEvent e) {
        return new Document("eventId", e.eventId()).append("exchange", e.exchange()).append("routingKey",
                e.routingKey()).append("type", e.type()).append("payload", e.payload()).append("occurredAt",
                        java.util.Date.from(e.occurredAt()));
    }

    @Test
    void publishesEachEventWithItsIdThenPullsIt() {
        when(mongo.find(any(Query.class), eq(Document.class), eq("orders"))).thenReturn(List.of(
                new Document("_id", "o-1").append("outbox", List.of(asStored(event("e-1")), asStored(event("e-2"))))));

        int published = relay.publishPending(Order.class, "outbox");

        assertThat(published).isEqualTo(2);
        assertThat(sent).extracting(m -> m.getMessageProperties().getMessageId()).containsExactly("e-1", "e-2");
        Message first = sent.get(0);
        assertThat(first.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(new String(first.getBody(), StandardCharsets.UTF_8)).contains("\"to\":\"SHIPPED\"")
                .contains("\"occurredAt\":\"2026-12-01T10:00:00Z\"");
        verify(ops, org.mockito.Mockito.times(2)).waitForConfirmsOrDie(anyLongValue());
        ArgumentCaptor<UpdateDefinition> pulls = ArgumentCaptor.forClass(UpdateDefinition.class);
        verify(mongo, org.mockito.Mockito.times(2)).updateFirst(any(Query.class), pulls.capture(), eq("orders"));
        assertThat(pulls.getAllValues().get(0).getUpdateObject().toJson()).contains("$pull").contains("e-1");
    }

    @Test
    void brokerFailureLeavesTheEventPendingAndStops() {
        when(mongo.find(any(Query.class), eq(Document.class), eq("orders"))).thenReturn(List.of(
                new Document("_id", "o-1").append("outbox", List.of(asStored(event("e-1")), asStored(event("e-2"))))));
        org.mockito.Mockito.doThrow(new AmqpException("nack")).when(ops).waitForConfirmsOrDie(anyLongValue());

        int published = relay.publishPending(Order.class, "outbox");

        assertThat(published).isZero();
        verify(mongo, never()).updateFirst(any(Query.class), any(UpdateDefinition.class), anyString());
    }

    @Test
    void nothingPendingPublishesNothing() {
        when(mongo.find(any(Query.class), eq(Document.class), eq("orders"))).thenReturn(List.of());

        assertThat(relay.publishPending(Order.class, "outbox")).isZero();
        verify(rabbit, never()).invoke(any());
    }

    @Test
    void ofSerialisesTheEventAndKeepsItsType() {
        OutboxEvent e = event("e-9");
        assertThat(e.type()).isEqualTo("OrderStatusChanged");
        assertThat(e.eventId()).isEqualTo("e-9");
        assertThat(e.payload()).contains("\"eventId\":\"e-9\"");
    }

    static final String STORED_TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void ofCapturesTheCurrentTrace() {
        io.opentelemetry.api.trace.Span span = io.opentelemetry.api.trace.Span.wrap(
                io.opentelemetry.api.trace.SpanContext.create("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7",
                        io.opentelemetry.api.trace.TraceFlags.getSampled(),
                        io.opentelemetry.api.trace.TraceState.getDefault()));
        try (var ignored = io.opentelemetry.context.Context.root().with(span).makeCurrent()) {
            assertThat(event("e-t").traceparent()).isEqualTo(STORED_TRACE);
        }
        assertThat(event("e-u").traceparent()).as("outside a request").isNull();
    }

    @Test
    void publishRunsUnderTheStoredTrace() {
        List<String> traceIds = new ArrayList<>();
        org.mockito.Mockito.doAnswer(inv -> traceIds.add(
                io.opentelemetry.api.trace.Span.current().getSpanContext().getTraceId())).when(ops)
                .send(anyString(), anyString(), any(Message.class));
        when(mongo.find(any(Query.class), eq(Document.class), eq("orders"))).thenReturn(List.of(
                new Document("_id", "o-1").append("outbox",
                        List.of(asStored(event("e-1")).append("traceparent", STORED_TRACE)))));

        relay.publishPending(Order.class, "outbox");

        assertThat(traceIds).containsExactly("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(io.opentelemetry.api.trace.Span.current().getSpanContext().isValid()).as("scope closed").isFalse();
    }

    @Test
    void eventWithoutTraceStartsANewOne() {
        // stored before PLAN.md 10.1, or appended outside any request: no traceparent field at all
        when(mongo.find(any(Query.class), eq(Document.class), eq("orders"))).thenReturn(List.of(
                new Document("_id", "o-1").append("outbox", List.of(asStored(event("e-1"))))));

        assertThat(relay.publishPending(Order.class, "outbox")).isEqualTo(1);
        assertThat(sent).hasSize(1);
    }

    private static long anyLongValue() {
        return org.mockito.ArgumentMatchers.anyLong();
    }
}
