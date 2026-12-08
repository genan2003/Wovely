package com.wovely.wovely.messaging;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import com.wovely.common.events.OrderStatusChanged;
import com.wovely.common.events.outbox.EmbeddedOutboxRelay;

/** Core's exchange for order, return, account and chat events (PLAN.md 8.3, ADR 0009). */
@Configuration
public class CoreEventsConfig {

    @Bean
    TopicExchange coreExchange() {
        return new TopicExchange(OrderStatusChanged.EXCHANGE, true, false);
    }

    @Bean
    EmbeddedOutboxRelay embeddedOutboxRelay(MongoTemplate mongo, RabbitTemplate rabbit) {
        return new EmbeddedOutboxRelay(mongo, rabbit);
    }
}
