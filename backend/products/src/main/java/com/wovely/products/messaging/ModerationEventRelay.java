package com.wovely.products.messaging;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.wovely.common.events.outbox.EmbeddedOutboxRelay;
import com.wovely.products.models.Product;

/** Publishes the ListingModerated events listings carry in {@code moderationOutbox} (PLAN.md 8.3, ADR 0009). */
@Component
public class ModerationEventRelay {

    private final EmbeddedOutboxRelay relay;

    public ModerationEventRelay(MongoTemplate mongo, RabbitTemplate rabbit) {
        this.relay = new EmbeddedOutboxRelay(mongo, rabbit);
    }

    @Scheduled(fixedDelayString = "${products.outbox.poll-ms:250}")
    public int publishPending() {
        return relay.publishPending(Product.class, "moderationOutbox");
    }
}
