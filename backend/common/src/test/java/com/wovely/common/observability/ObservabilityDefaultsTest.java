package com.wovely.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

/** PLAN.md 10.1 — telemetry leaves a service only when an OTLP endpoint is configured. */
class ObservabilityDefaultsTest {

    private MockEnvironment apply(Map<String, Object> props) {
        MockEnvironment env = new MockEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("test", props));
        new ObservabilityDefaults().postProcessEnvironment(env, null);
        return env;
    }

    @Test
    void withoutAnEndpointNothingIsExported() {
        MockEnvironment env = apply(Map.of());
        assertThat(env.getProperty("management.tracing.export.otlp.enabled")).isEqualTo("false");
        assertThat(env.getProperty("management.otlp.metrics.export.enabled")).isEqualTo("false");
        assertThat(env.getProperty("management.logging.export.otlp.enabled")).isEqualTo("false");
    }

    @Test
    void anEndpointTurnsOnTracesMetricsAndLogs() {
        MockEnvironment env = apply(Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://otel-collector:4318/"));
        assertThat(env.getProperty("management.tracing.export.otlp.enabled")).isEqualTo("true");
        assertThat(env.getProperty("management.opentelemetry.tracing.export.otlp.endpoint"))
                .isEqualTo("http://otel-collector:4318/v1/traces");
        assertThat(env.getProperty("management.otlp.metrics.export.url")).isEqualTo("http://otel-collector:4318/v1/metrics");
        assertThat(env.getProperty("management.opentelemetry.logging.export.otlp.endpoint"))
                .isEqualTo("http://otel-collector:4318/v1/logs");
        assertThat(env.getProperty("management.otlp.metrics.export.step")).isEqualTo("15s");
        // dashboards and alert rules read http_server_requests_seconds_*: OTLP timers default to milliseconds
        assertThat(env.getProperty("management.otlp.metrics.export.base-time-unit")).isEqualTo("seconds");
    }

    @Test
    void theTraceIsPropagatedEvenWithoutAnEndpoint() {
        // Boot 4 replaces the W3C propagator with a no-op when tracing export is off as a whole, so only the OTLP
        // exporter is switched off: services still pass traceparent on and log one trace id per request.
        assertThat(apply(Map.of()).getProperty("management.tracing.export.enabled")).isEqualTo("true");
        assertThat(apply(Map.of("OTEL_EXPORTER_OTLP_ENDPOINT", "http://c:4318")).getProperty(
                "management.tracing.export.enabled")).isEqualTo("true");
    }

    @Test
    void messagesCarryTheTraceAndEverythingIsSampledByDefault() {
        MockEnvironment env = apply(Map.of());
        assertThat(env.getProperty("spring.rabbitmq.template.observation-enabled")).isEqualTo("true");
        assertThat(env.getProperty("spring.rabbitmq.listener.simple.observation-enabled")).isEqualTo("true");
        assertThat(env.getProperty("management.tracing.sampling.probability")).isEqualTo("1.0");
    }

    @Test
    void aServiceOrTheEnvironmentStillWins() {
        MockEnvironment env = apply(Map.of("management.tracing.sampling.probability", "0.1",
                "TRACING_SAMPLING", "0.5"));
        assertThat(env.getProperty("management.tracing.sampling.probability")).isEqualTo("0.1");
        assertThat(apply(Map.of("TRACING_SAMPLING", "0.5")).getProperty("management.tracing.sampling.probability"))
                .isEqualTo("0.5");
    }
}
