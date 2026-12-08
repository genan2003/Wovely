package com.wovely.common.observability;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Outbox lag (PLAN.md 10.1): {@code wovely.outbox.pending} (events waiting) and {@code wovely.outbox.oldest.age}
 * (seconds since the oldest waiting event happened) per outbox. The probes run when the registry is read (every
 * export), never on the request path. A failing probe reads NaN instead of breaking the export.
 */
public final class OutboxMetrics {

    public static final String PENDING = "wovely.outbox.pending";
    public static final String OLDEST_AGE = "wovely.outbox.oldest.age";

    private OutboxMetrics() {
    }

    public static void register(MeterRegistry registry, String outbox, Supplier<Long> pending,
            Supplier<Instant> oldest) {
        Gauge.builder(PENDING, () -> safe(() -> pending.get().doubleValue()))
                .tag("outbox", outbox).description("Events waiting in the outbox").register(registry);
        Gauge.builder(OLDEST_AGE, () -> safe(() -> {
            Instant at = oldest.get();
            return at == null ? 0.0 : Math.max(0, Duration.between(at, Instant.now()).toMillis() / 1000.0);
        })).tag("outbox", outbox).baseUnit("seconds").description("Age of the oldest waiting event").register(registry);
    }

    /** An embedded outbox (ADR 0009): documents whose {@code field} list is not empty; age of the oldest first event. */
    public static void embedded(MeterRegistry registry, String outbox,
            org.springframework.data.mongodb.core.MongoTemplate mongo, Class<?> entity, String field) {
        String collection = mongo.getCollectionName(entity);
        org.springframework.data.mongodb.core.query.Criteria pending =
                org.springframework.data.mongodb.core.query.Criteria.where(field + ".0").exists(true);
        register(registry, outbox, () -> mongo.count(new org.springframework.data.mongodb.core.query.Query(pending), collection),
                () -> {
                    var q = new org.springframework.data.mongodb.core.query.Query(pending)
                            .with(org.springframework.data.domain.Sort.by(field + ".0.occurredAt")).limit(1);
                    q.fields().include(field);
                    org.bson.Document doc = mongo.findOne(q, org.bson.Document.class, collection);
                    if (doc == null) {
                        return null;
                    }
                    var events = doc.getList(field, org.bson.Document.class, java.util.List.of());
                    return events.isEmpty() ? null : instant(events.get(0).get("occurredAt"));
                });
    }

    /**
     * A flag outbox (ADR 0001): documents with {@code flag = true}; the oldest by {@code timeField}, or no age when the
     * documents carry no time ({@code timeField} null).
     */
    public static void flag(MeterRegistry registry, String outbox, org.springframework.data.mongodb.core.MongoTemplate mongo,
            Class<?> entity, String flag, String timeField) {
        String collection = mongo.getCollectionName(entity);
        org.springframework.data.mongodb.core.query.Criteria pending =
                org.springframework.data.mongodb.core.query.Criteria.where(flag).is(true);
        register(registry, outbox, () -> mongo.count(new org.springframework.data.mongodb.core.query.Query(pending), collection),
                () -> {
                    if (timeField == null) {
                        return null;
                    }
                    var q = new org.springframework.data.mongodb.core.query.Query(pending)
                            .with(org.springframework.data.domain.Sort.by(timeField)).limit(1);
                    q.fields().include(timeField);
                    org.bson.Document doc = mongo.findOne(q, org.bson.Document.class, collection);
                    return doc == null ? null : instant(doc.get(timeField));
                });
    }

    private static Instant instant(Object value) {
        if (value instanceof java.util.Date d) {
            return d.toInstant();
        }
        return value instanceof Instant i ? i : null;
    }

    private static double safe(Supplier<Double> probe) {
        try {
            return probe.get();
        } catch (RuntimeException e) {
            return Double.NaN;
        }
    }
}
