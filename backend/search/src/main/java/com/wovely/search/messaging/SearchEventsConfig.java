package com.wovely.search.messaging;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.wovely.common.events.ProductChanged;
import com.wovely.common.events.StockChanged;

/**
 * The search service's subscriptions (PLAN.md 8.2): durable quorum queues on products' and inventory's exchanges,
 * each with a dead-letter queue for messages that keep failing. Declarations are idempotent, so any service can
 * start first.
 */
@Configuration
public class SearchEventsConfig {

    public static final String PRODUCT_QUEUE = "search.product-changed";
    public static final String PRODUCT_DLQ = "search.product-changed.dlq";
    public static final String STOCK_QUEUE = "search.stock-changed";
    public static final String STOCK_DLQ = "search.stock-changed.dlq";
    public static final String MEDIA_QUEUE = "search.media-analyzed";
    public static final String MEDIA_DLQ = "search.media-analyzed.dlq";

    @Bean
    TopicExchange mediaExchange() {
        return new TopicExchange(com.wovely.common.events.MediaAnalyzed.EXCHANGE, true, false);
    }

    @Bean
    Queue mediaAnalyzedQueue() {
        return QueueBuilder.durable(MEDIA_QUEUE).quorum()
                .deadLetterExchange(StockChanged.DLX).deadLetterRoutingKey(MEDIA_DLQ).build();
    }

    @Bean
    Queue mediaAnalyzedDlq() {
        return QueueBuilder.durable(MEDIA_DLQ).quorum().build();
    }

    @Bean
    Binding mediaAnalyzedBinding() {
        return BindingBuilder.bind(mediaAnalyzedQueue()).to(mediaExchange())
                .with(com.wovely.common.events.MediaAnalyzed.ROUTING_KEY);
    }

    @Bean
    Binding mediaDlqBinding() {
        return BindingBuilder.bind(mediaAnalyzedDlq()).to(deadLetterExchange()).with(MEDIA_DLQ);
    }

    @Bean
    TopicExchange productsExchange() {
        return new TopicExchange(ProductChanged.EXCHANGE, true, false);
    }

    @Bean
    TopicExchange inventoryExchange() {
        return new TopicExchange(StockChanged.EXCHANGE, true, false);
    }

    @Bean
    DirectExchange deadLetterExchange() {
        return new DirectExchange(StockChanged.DLX, true, false);
    }

    @Bean
    Queue productChangedQueue() {
        return QueueBuilder.durable(PRODUCT_QUEUE).quorum()
                .deadLetterExchange(StockChanged.DLX).deadLetterRoutingKey(PRODUCT_DLQ).build();
    }

    @Bean
    Queue productChangedDlq() {
        return QueueBuilder.durable(PRODUCT_DLQ).quorum().build();
    }

    @Bean
    Queue stockChangedQueue() {
        return QueueBuilder.durable(STOCK_QUEUE).quorum()
                .deadLetterExchange(StockChanged.DLX).deadLetterRoutingKey(STOCK_DLQ).build();
    }

    @Bean
    Queue stockChangedDlq() {
        return QueueBuilder.durable(STOCK_DLQ).quorum().build();
    }

    @Bean
    Binding productChangedBinding() {
        return BindingBuilder.bind(productChangedQueue()).to(productsExchange()).with(ProductChanged.ROUTING_KEY);
    }

    @Bean
    Binding stockChangedBinding() {
        return BindingBuilder.bind(stockChangedQueue()).to(inventoryExchange()).with(StockChanged.ROUTING_KEY);
    }

    @Bean
    Binding productDlqBinding() {
        return BindingBuilder.bind(productChangedDlq()).to(deadLetterExchange()).with(PRODUCT_DLQ);
    }

    @Bean
    Binding stockDlqBinding() {
        return BindingBuilder.bind(stockChangedDlq()).to(deadLetterExchange()).with(STOCK_DLQ);
    }

    @Bean
    MessageConverter jsonMessageConverter() {
        return new JacksonJsonMessageConverter();
    }
}
