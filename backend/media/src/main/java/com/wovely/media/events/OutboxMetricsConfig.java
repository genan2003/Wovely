package com.wovely.media.events;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import com.wovely.common.observability.OutboxMetrics;
import com.wovely.media.models.Media;

import io.micrometer.core.instrument.binder.MeterBinder;

/** Outbox lag of MediaReady (dated by {@code readyAt}) and MediaAnalyzed (count only) — PLAN.md 10.1. */
@Configuration
public class OutboxMetricsConfig {

    @Bean
    MeterBinder mediaOutboxMetrics(MongoTemplate mongo) {
        return registry -> {
            OutboxMetrics.flag(registry, "media.ready", mongo, Media.class, "outboxPending", "readyAt");
            OutboxMetrics.flag(registry, "media.analyzed", mongo, Media.class, "analyzedOutboxPending", null);
        };
    }
}
