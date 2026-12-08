package com.wovely.inventory.stock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import com.wovely.common.observability.OutboxMetrics;
import com.wovely.inventory.models.InventoryItem;

import io.micrometer.core.instrument.binder.MeterBinder;

/** Outbox lag of StockChanged (PLAN.md 10.1); StockLedger stamps {@code updatedAt} with every change. */
@Configuration
public class OutboxMetricsConfig {

    @Bean
    MeterBinder stockOutboxMetrics(MongoTemplate mongo) {
        return registry -> OutboxMetrics.flag(registry, "inventory.stock", mongo, InventoryItem.class, "outboxPending",
                "updatedAt");
    }
}
