package com.wovely.notifications.messaging;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.wovely.common.events.DisputeChanged;
import com.wovely.common.events.ListingModerated;
import com.wovely.common.events.MessageSent;
import com.wovely.common.events.OrderStatusChanged;
import com.wovely.common.events.PenaltyApplied;
import com.wovely.common.events.ReturnStatusChanged;
import com.wovely.common.events.StockChanged;

/**
 * One durable quorum queue per event, each with a dead-letter queue for messages that keep failing (PLAN.md 8.3).
 * Declarations are idempotent, so any service can start first.
 */
@Configuration
public class NotificationEventsConfig {

    public static final String ORDER_QUEUE = "notifications.order-status-changed";
    public static final String RETURN_QUEUE = "notifications.return-status-changed";
    public static final String DISPUTE_QUEUE = "notifications.dispute-changed";
    public static final String LISTING_QUEUE = "notifications.listing-moderated";
    public static final String PENALTY_QUEUE = "notifications.penalty-applied";
    public static final String CHAT_QUEUE = "notifications.message-sent";

    @Bean
    Declarables notificationTopology() {
        TopicExchange core = new TopicExchange(OrderStatusChanged.EXCHANGE, true, false);
        TopicExchange products = new TopicExchange(ListingModerated.EXCHANGE, true, false);
        DirectExchange dlx = new DirectExchange(StockChanged.DLX, true, false);
        java.util.List<org.springframework.amqp.core.Declarable> all = new java.util.ArrayList<>(
                java.util.List.of(core, products, dlx));
        subscribe(all, ORDER_QUEUE, core, OrderStatusChanged.ROUTING_KEY, dlx);
        subscribe(all, RETURN_QUEUE, core, ReturnStatusChanged.ROUTING_KEY, dlx);
        subscribe(all, DISPUTE_QUEUE, core, DisputeChanged.ROUTING_KEY, dlx);
        subscribe(all, PENALTY_QUEUE, core, PenaltyApplied.ROUTING_KEY, dlx);
        subscribe(all, CHAT_QUEUE, core, MessageSent.ROUTING_KEY, dlx);
        subscribe(all, LISTING_QUEUE, products, ListingModerated.ROUTING_KEY, dlx);
        return new Declarables(all);
    }

    private static void subscribe(java.util.List<org.springframework.amqp.core.Declarable> all, String name,
            TopicExchange exchange, String routingKey, DirectExchange dlx) {
        String dlq = name + ".dlq";
        Queue queue = QueueBuilder.durable(name).quorum().deadLetterExchange(dlx.getName())
                .deadLetterRoutingKey(dlq).build();
        Queue deadLetters = QueueBuilder.durable(dlq).quorum().build();
        Binding binding = BindingBuilder.bind(queue).to(exchange).with(routingKey);
        Binding dlqBinding = BindingBuilder.bind(deadLetters).to(dlx).with(dlq);
        all.addAll(java.util.List.of(queue, deadLetters, binding, dlqBinding));
    }

    @Bean
    MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
