package com.wovely.common.observability;

import java.util.HashMap;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Observability defaults for every service that uses wovely-common (PLAN.md 10.1, ADR 0012), added with the lowest
 * precedence so a service's properties and the environment still win.
 * <ul>
 * <li>{@code OTEL_EXPORTER_OTLP_ENDPOINT} (e.g. {@code http://otel-collector:4318}) turns on the OTLP export of
 * traces, metrics (every 15 s) and logs; without it nothing leaves the process, so the default stack stays quiet.
 * Trace context is propagated (W3C {@code traceparent}) either way.</li>
 * <li>{@code TRACING_SAMPLING} (default 1.0) is the share of traces kept.</li>
 * <li>RabbitMQ sends and listeners are observed, so the trace travels in the message headers.</li>
 * </ul>
 */
public class ObservabilityDefaults implements EnvironmentPostProcessor {

    static final String SOURCE = "wovelyObservabilityDefaults";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        Map<String, Object> d = new HashMap<>();
        String endpoint = env.getProperty("OTEL_EXPORTER_OTLP_ENDPOINT", "").strip().replaceAll("/+$", "");
        boolean export = !endpoint.isEmpty();
        // Export stays on as a whole and only the OTLP exporter follows the endpoint: Boot 4 swaps the W3C propagator
        // for a no-op when tracing export is off, and traceparent must still travel between services.
        d.put("management.tracing.export.enabled", "true");
        d.put("management.tracing.export.otlp.enabled", String.valueOf(export));
        d.put("management.otlp.metrics.export.enabled", String.valueOf(export));
        d.put("management.logging.export.otlp.enabled", String.valueOf(export));
        if (export) {
            d.put("management.opentelemetry.tracing.export.otlp.endpoint", endpoint + "/v1/traces");
            d.put("management.otlp.metrics.export.url", endpoint + "/v1/metrics");
            d.put("management.opentelemetry.logging.export.otlp.endpoint", endpoint + "/v1/logs");
            d.put("management.otlp.metrics.export.step", "15s");
            d.put("management.otlp.metrics.export.base-time-unit", "seconds"); // http_server_requests_seconds_*
        }
        d.put("management.tracing.sampling.probability", env.getProperty("TRACING_SAMPLING", "1.0"));
        d.put("spring.rabbitmq.template.observation-enabled", "true");
        d.put("spring.rabbitmq.listener.simple.observation-enabled", "true");
        // Percentile histograms for latency panels (RED): Prometheus computes p50/p95/p99 from the buckets
        d.put("management.metrics.distribution.percentiles-histogram.http.server.requests", "true");
        env.getPropertySources().addLast(new MapPropertySource(SOURCE, d));
    }
}
