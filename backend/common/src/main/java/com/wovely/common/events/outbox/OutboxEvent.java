package com.wovely.common.events.outbox;

import java.time.Instant;

import tools.jackson.databind.json.JsonMapper;

/**
 * An event waiting inside the document it belongs to (PLAN.md 8.3, ADR 0009). Appending it to the aggregate's
 * {@code outbox} list before the aggregate is saved makes the change and the event one single-document write, which is
 * atomic on a standalone MongoDB. {@link EmbeddedOutboxRelay} publishes it and then removes it.
 *
 * @param eventId    unique id, used as the AMQP message id: consumers dedupe on it
 * @param exchange   topic exchange to publish to
 * @param routingKey routing key
 * @param type       simple name of the event record, for logs and tools
 * @param payload    the event as JSON, exactly as it goes on the wire
 * @param occurredAt  when the change happened
 * @param traceparent W3C trace context of the change (PLAN.md 10.1), {@code null} outside a trace or for events
 *                    stored before it; the relay publishes under it so the trace continues
 */
public record OutboxEvent(String eventId, String exchange, String routingKey, String type, String payload,
        Instant occurredAt, String traceparent) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static OutboxEvent of(String exchange, String routingKey, String eventId, Object event) {
        return new OutboxEvent(eventId, exchange, routingKey, event.getClass().getSimpleName(),
                JSON.writeValueAsString(event), Instant.now(),
                com.wovely.common.observability.TraceContext.currentTraceparent());
    }
}
