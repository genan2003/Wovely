package com.wovely.common.observability;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;

/**
 * Instrumentation Spring Boot does not do on its own (PLAN.md 10.1, ADR 0012). Runs after Boot's OpenTelemetry SDK
 * auto-configuration, so the log appender's {@code @ConditionalOnBean(OpenTelemetry.class)} can see the SDK.
 */
@AutoConfiguration(afterName = "org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration")
public class ObservabilityConfig {

    /**
     * Keeps idle background work out of the traces: every outbox relay polls MongoDB several times a second, and the
     * outbox gauges query it at every export, which would otherwise be one trace per poll (~20 per second on an idle
     * stack) and bury the requests in Tempo. Scheduled executions are not observed, nor is a MongoDB command that runs
     * outside any request, listener or other observation. An outbox publish still gets its producer span, in the trace
     * of the change that wrote the event ({@code OutboxEvent.traceparent}).
     */
    @Bean
    io.micrometer.observation.ObservationPredicate wovelyQuietBackgroundWork() {
        return (name, context) -> {
            if ("tasks.scheduled.execution".equals(name)) {
                return false;
            }
            // a rejected observation still leaves a no-op one in scope (Micrometer 1.16), which is no real parent
            io.micrometer.observation.ObservationView parent = context.getParentObservation();
            boolean inSomething = parent != null && !(parent instanceof io.micrometer.observation.Observation o && o.isNoop());
            return !"spring.data.mongodb.command".equals(name) || inSomething;
        };
    }

    /** A span per MongoDB command, child of the current request or listener span. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = { "com.mongodb.MongoClientSettings",
            "org.springframework.data.mongodb.observability.MongoObservationCommandListener",
            "org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer" })
    static class MongoTracing {

        @Bean
        org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer mongoObservation(
                ObjectProvider<ObservationRegistry> registry) {
            return settings -> {
                ObservationRegistry r = registry.getIfAvailable(() -> ObservationRegistry.NOOP);
                settings.contextProvider(org.springframework.data.mongodb.observability.ContextProviderFactory.create(r))
                        .addCommandListener(
                                new org.springframework.data.mongodb.observability.MongoObservationCommandListener(r));
            };
        }
    }

    /**
     * Sends log events over OTLP to Loki (through the collector), with the trace and span ids, when log export is on.
     * Console output stays as it is.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(OpenTelemetryAppender.class)
    @ConditionalOnProperty(name = "management.logging.export.otlp.enabled", havingValue = "true")
    static class LogExport {

        @Bean
        @ConditionalOnBean(OpenTelemetry.class)
        SmartInitializingSingleton otelLogbackAppender(OpenTelemetry openTelemetry) {
            return () -> {
                if (!(org.slf4j.LoggerFactory.getILoggerFactory() instanceof ch.qos.logback.classic.LoggerContext ctx)) {
                    return;
                }
                ch.qos.logback.classic.Logger root = ctx.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
                if (root.getAppender("OTEL") == null) {
                    OpenTelemetryAppender appender = new OpenTelemetryAppender();
                    appender.setContext(ctx);
                    appender.setName("OTEL");
                    appender.setCaptureMdcAttributes("correlationId");
                    appender.start();
                    root.addAppender(appender);
                }
                OpenTelemetryAppender.install(openTelemetry);
            };
        }
    }
}
