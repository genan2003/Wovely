package com.wovely.wovely.messaging;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import com.wovely.common.observability.OutboxMetrics;
import com.wovely.wovely.models.ChatMessage;
import com.wovely.wovely.models.Order;
import com.wovely.wovely.models.ReturnRequest;
import com.wovely.wovely.models.User;

import io.micrometer.core.instrument.binder.MeterBinder;

/** Outbox lag of core's notification events (PLAN.md 10.1): pending + oldest age per source. */
@Configuration
public class OutboxMetricsConfig {

    @Bean
    MeterBinder coreOutboxMetrics(MongoTemplate mongo) {
        return registry -> {
            OutboxMetrics.embedded(registry, "core.orders", mongo, Order.class, "outbox");
            OutboxMetrics.embedded(registry, "core.returns", mongo, ReturnRequest.class, "outbox");
            OutboxMetrics.embedded(registry, "core.users", mongo, User.class, "outbox");
            OutboxMetrics.embedded(registry, "core.chat", mongo, ChatMessage.class, "outbox");
        };
    }
}
