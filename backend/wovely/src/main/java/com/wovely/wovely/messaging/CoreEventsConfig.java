package com.wovely.wovely.messaging;

import java.util.ArrayList;
import java.util.List;

import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import com.wovely.common.events.OrderInstructions;
import com.wovely.common.events.OrderStatusChanged;
import com.wovely.common.events.outbox.EmbeddedOutboxRelay;

/** Core's exchange for order, return, account and chat events (PLAN.md 8.3, ADR 0009). */
@Configuration
public class CoreEventsConfig {

    @Bean
    TopicExchange coreExchange() {
        return new TopicExchange(OrderStatusChanged.EXCHANGE, true, false);
    }

    /**
     * Payments and inventory own these queues. Core declares them too, because RabbitMQ drops a message no queue wants,
     * and these carry refunds, payouts and restocks (PLAN.md 8.4).
     */
    @Bean
    Declarables orderInstructionQueues() {
        List<Declarable> all = new ArrayList<>(OrderInstructions.settlements().getDeclarables());
        all.addAll(OrderInstructions.stockReleases().getDeclarables());
        return new Declarables(all);
    }

    @Bean
    EmbeddedOutboxRelay embeddedOutboxRelay(MongoTemplate mongo, RabbitTemplate rabbit) {
        return new EmbeddedOutboxRelay(mongo, rabbit);
    }
}
