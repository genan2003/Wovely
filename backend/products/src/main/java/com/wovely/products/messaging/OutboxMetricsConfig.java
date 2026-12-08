package com.wovely.products.messaging;

import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.time.Instant;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import com.wovely.common.observability.OutboxMetrics;
import com.wovely.products.models.Product;

import io.micrometer.core.instrument.binder.MeterBinder;

/**
 * Outbox lag of products (PLAN.md 10.1): ProductChanged (flag; {@code contentVersion} is a hybrid clock in microseconds,
 * so the oldest pending version dates it) and ListingModerated (embedded).
 */
@Configuration
public class OutboxMetricsConfig {

    @Bean
    MeterBinder productsOutboxMetrics(MongoTemplate mongo) {
        return registry -> {
            OutboxMetrics.register(registry, "products.listings",
                    () -> mongo.count(new Query(where("outboxPending").is(true)), Product.class),
                    () -> {
                        Product oldest = mongo.findOne(new Query(where("outboxPending").is(true))
                                .with(Sort.by("contentVersion")).limit(1), Product.class);
                        Long v = oldest == null ? null : oldest.getContentVersion();
                        return v == null ? null : Instant.ofEpochSecond(v / 1_000_000, (v % 1_000_000) * 1_000);
                    });
            OutboxMetrics.embedded(registry, "products.moderation", mongo, Product.class, "moderationOutbox");
        };
    }
}
