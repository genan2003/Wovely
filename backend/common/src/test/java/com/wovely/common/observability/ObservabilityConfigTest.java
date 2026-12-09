package com.wovely.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;

/** PLAN.md 10.1 — with log export on, every log line also goes over OTLP (to Loki, with its trace id). */
class ObservabilityConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(
            AutoConfigurations.of(ObservabilityConfig.class, OpenTelemetrySdkAutoConfiguration.class));

    private static Logger root() {
        return ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    }

    @AfterEach
    void detach() {
        root().detachAppender("OTEL");
    }

    @Test
    void logExportInstallsTheOtlpAppender() {
        runner.withPropertyValues("management.logging.export.otlp.enabled=true")
                .run(ctx -> assertThat(root().getAppender("OTEL")).as("OTLP log appender").isNotNull());
    }

    @Test
    void withoutLogExportNoAppender() {
        runner.withPropertyValues("management.logging.export.otlp.enabled=false")
                .run(ctx -> assertThat(root().getAppender("OTEL")).isNull());
    }

    // ---- final review: idle @Scheduled relay polls must not flood Tempo with one trace each

    private static io.micrometer.observation.Observation.Context context(String name,
            io.micrometer.observation.Observation parent) {
        io.micrometer.observation.Observation.Context c = new io.micrometer.observation.Observation.Context();
        c.setName(name);
        c.setParentObservation(parent);
        return c;
    }

    @Test
    void scheduledTaskExecutionsAreNotObserved() {
        runner.run(ctx -> {
            var noise = ctx.getBean("wovelyQuietBackgroundWork", io.micrometer.observation.ObservationPredicate.class);
            assertThat(noise.test("tasks.scheduled.execution", context("tasks.scheduled.execution", null))).isFalse();
        });
    }

    @Test
    void mongoCommandsOutsideAnyRequestAreNotObserved() {
        runner.run(ctx -> {
            var noise = ctx.getBean("wovelyQuietBackgroundWork", io.micrometer.observation.ObservationPredicate.class);
            assertThat(noise.test("spring.data.mongodb.command", context("spring.data.mongodb.command", null)))
                    .as("relay poll / gauge probe").isFalse();
            // a rejected @Scheduled execution still leaves a no-op observation in scope: it is no real parent
            assertThat(noise.test("spring.data.mongodb.command",
                    context("spring.data.mongodb.command", io.micrometer.observation.Observation.NOOP)))
                    .as("inside a rejected scheduled execution").isFalse();
            var registry = io.micrometer.observation.ObservationRegistry.create();
            registry.observationConfig().observationHandler(c -> true); // a registry that records (not no-op)
            var request = io.micrometer.observation.Observation.createNotStarted("http.server.requests", registry);
            assertThat(request.isNoop()).isFalse();
            assertThat(noise.test("spring.data.mongodb.command", context("spring.data.mongodb.command", request)))
                    .as("inside a request").isTrue();
            assertThat(noise.test("http.server.requests", context("http.server.requests", null))).isTrue();
            assertThat(noise.test("spring.rabbit.template", context("spring.rabbit.template", null)))
                    .as("an outbox publish still gets its producer span").isTrue();
        });
    }
}
