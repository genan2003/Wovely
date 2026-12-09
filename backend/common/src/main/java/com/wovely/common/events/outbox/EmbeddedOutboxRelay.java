package com.wovely.common.events.outbox;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import com.wovely.common.observability.TraceContext;

import io.opentelemetry.context.Scope;

/**
 * Publishes the {@link OutboxEvent}s stored inside documents (PLAN.md 8.3, ADR 0009). For each document with a
 * non-empty outbox it sends the events in order, waits for the broker's confirm, then {@code $pull}s that event by id.
 * A failure stops the round and leaves the rest pending for the next one. A crash between the confirm and the pull
 * sends the event again: delivery is at least once and consumers dedupe on the message id.
 * <p>
 * Each event is sent under the trace context stored with it (PLAN.md 10.1), so the publish span and the consumers'
 * spans belong to the request that made the change.
 */
public class EmbeddedOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(EmbeddedOutboxRelay.class);
    public static final int BATCH = 200;
    static final long CONFIRM_TIMEOUT_MS = 5_000;

    private final MongoTemplate mongo;
    private final RabbitTemplate rabbit;

    public EmbeddedOutboxRelay(MongoTemplate mongo, RabbitTemplate rabbit) {
        this.mongo = mongo;
        this.rabbit = rabbit;
    }

    /** Publishes what is pending in {@code outboxField} of {@code entity}'s collection; returns how many went out. */
    public int publishPending(Class<?> entity, String outboxField) {
        String collection = mongo.getCollectionName(entity);
        Query pending = new Query(where(outboxField + ".0").exists(true)).limit(BATCH)
                .with(Sort.by(outboxField + ".0.occurredAt"));
        pending.fields().include(outboxField);
        int published = 0;
        for (Document doc : mongo.find(pending, Document.class, collection)) {
            List<Document> events = doc.getList(outboxField, Document.class, List.of());
            for (Document event : events) {
                String eventId = event.getString("eventId");
                try {
                    send(event);
                } catch (RuntimeException e) {
                    log.warn("{} {} from {} not published yet: {}", event.getString("type"), eventId, collection,
                            e.getMessage());
                    return published;
                }
                mongo.updateFirst(new Query(where("_id").is(doc.get("_id"))),
                        new Update().pull(outboxField, new Document("eventId", eventId)), collection);
                published++;
            }
        }
        return published;
    }

    private void send(Document event) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding(StandardCharsets.UTF_8.name());
        props.setMessageId(event.getString("eventId"));
        props.setType(event.getString("type"));
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        Message message = MessageBuilder.withBody(event.getString("payload").getBytes(StandardCharsets.UTF_8))
                .andProperties(props).build();
        try (Scope ignored = TraceContext.parse(event.getString("traceparent")).makeCurrent()) {
            rabbit.invoke(ops -> {
                ops.send(event.getString("exchange"), event.getString("routingKey"), message);
                ops.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
                return null;
            });
        }
    }
}
