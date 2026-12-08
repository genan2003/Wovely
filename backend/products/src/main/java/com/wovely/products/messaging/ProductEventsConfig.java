package com.wovely.products.messaging;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.wovely.common.events.ProductChanged;

/** Products owns the {@value ProductChanged#EXCHANGE} exchange (PLAN.md 8.2); consumers declare their own queues. */
@Configuration
public class ProductEventsConfig {

    @Bean
    TopicExchange productsExchange() {
        return new TopicExchange(ProductChanged.EXCHANGE, true, false);
    }
}
