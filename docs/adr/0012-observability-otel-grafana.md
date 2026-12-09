# ADR 0012 — Observability: OpenTelemetry through one collector into Tempo, Prometheus, Loki and Grafana

- **Status**: accepted (2026-12-10) · PLAN.md 10.1
- **Deciders**: team
- **Design**: `docs/superpowers/specs/2026-12-09-observability-design.md`, plan
  `docs/superpowers/plans/2026-12-10-observability.md`

## Context
Seven Spring services, a gateway and RabbitMQ handle a single checkout, but all we had was a correlation id in logs and
actuator health. Nobody could see where a slow checkout spent its time, whether an outbox was stuck, how many messages
sat in a dead-letter queue, or which log lines belonged to one request. Two constraints shaped the choice: the default
`make up` stack must stay as light as before, and the course project runs on laptops with ~16 GB of RAM.

## Decision
1. **Spring Boot's own OpenTelemetry support, not the OTel Java agent.** `spring-boot-starter-opentelemetry` in
   wovely-common (and the gateway) gives Micrometer Observation → OTel spans, OTLP metrics and OTLP logs. Nothing to
   add to the images, and the behaviour is testable in ITs (`TracePropagationIT`, `GatewayRoutingIT`).
   `ObservabilityDefaults` (an `EnvironmentPostProcessor`) sets the defaults for every service: Rabbit template and
   listener observation, Mongo command spans (`ObservabilityConfig`), request histograms, sampling from
   `TRACING_SAMPLING` (default 1.0).
2. **Export only when `OTEL_EXPORTER_OTLP_ENDPOINT` is set.** Only the OTLP *exporters* follow the endpoint
   (`management.tracing.export.otlp.enabled`, `management.otlp.metrics.export.enabled`,
   `management.logging.export.otlp.enabled`). Tracing export as a whole stays on: Spring Boot 4 swaps the W3C
   propagator for a no-op when `management.tracing.export.enabled=false`, which silently stopped `traceparent` from
   travelling between services (found while implementing; regression tests above). The gateway, which doesn't use
   wovely-common, takes `OTEL_EXPORT_ENABLED`.
3. **The trace survives the outbox.** `OutboxEvent` stores the `traceparent` of the change that appended it;
   `EmbeddedOutboxRelay` publishes under that context, so a checkout's trace continues through RabbitMQ into the
   notifications consumer even though the relay runs later on a scheduler.
4. **One collector** (`otel/opentelemetry-collector-contrib`) receives OTLP from every service and fans out: traces →
   **Tempo**, metrics → **Prometheus** (scraping the collector's Prometheus exporter), logs → **Loki** (native OTLP
   ingest, `trace_id`/`span_id` as structured metadata). The collector also scrapes RabbitMQ's built-in Prometheus
   endpoint (`:15692`, per-queue depth) for the DLQ panels. Services never talk to the backends directly, so a backend
   can be swapped by changing one file.
5. **Logs over OTLP, not by tailing Docker logs** (the design said "the collector tails Docker logs"). The Logback
   OTLP appender was already there; tailing would need the Docker socket or the log directory mounted into the
   collector, and the JSON lines would have to be parsed back into trace ids. Console output is unchanged.
6. **Business signals as plain Micrometer meters**: `wovely.checkout{outcome}` (`CheckoutMetrics`),
   `wovely.stock.reservations{outcome}` (`StockLedger`), `wovely.outbox.pending` / `wovely.outbox.oldest.age`
   (`OutboxMetrics`, read at export time, never on the request path).
7. **Compose profile `observability`** (`make up-observability`). Grafana on `127.0.0.1:3000` only, admin password
   from `.env` (the make target refuses to start without one), anonymous access and sign-up off. Datasources,
   dashboards (`wovely-red`, `wovely-business`) and Prometheus alert rules (`OutboxLagHigh` > 30 s for 2 min,
   `High5xxRate` > 1 % for 5 min) are files in `infra/observability/`, checked in CI by `make check-observability`
   (collector `validate`, `promtool check config` + rule unit tests, dashboard lint).

## Alternatives considered
- **OTel Java agent**: zero code, but another jar in every image, bytecode instrumentation that overlaps Micrometer's,
  and nothing we could assert in a Spring test.
- **ELK / OpenSearch for logs**: we already run OpenSearch for search, but mixing operational logs into the catalog
  cluster couples two very different workloads; Loki is far lighter for this volume and links natively to Tempo.
- **Jaeger** instead of Tempo: fine for traces, but Tempo + Loki + Prometheus share Grafana's trace↔log↔metric links.
- **Prometheus scraping each service's `/actuator/prometheus`**: works, but exposes another endpoint per service and
  needs a scrape target per container; OTLP push through the collector keeps services' exposure at `health` only.

## Consequences
- With the profile the stack needs roughly 1.5 GB more RAM; without it nothing changes and nothing is exported.
- 100 % sampling is for dev; set `TRACING_SAMPLING` lower anywhere with real traffic.
- If the collector is down, services keep serving (export is asynchronous; batches are dropped) and log a WARN/ERROR
  per export interval. Verified by running the Postman scenario with the collector stopped.
- Flag outboxes (stock, listing, media: one flag per document, no per-event record) still start a new trace when they
  publish. Only embedded-outbox events (orders, returns, users, chat, moderation) continue the request's trace.
- The gateway's own log lines are not exported (it doesn't use wovely-common's appender); its spans and metrics are.
- Loki and the collector images have no shell or HTTP client, so they have no Compose healthcheck; Grafana's
  datasource check shows their state.
- Tempo 3 runs as a single binary with local storage (48 h retention); Loki keeps 7 days; Prometheus 7 days.
