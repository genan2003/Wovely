# Observability — design (PLAN.md 10.1)

Approved 2026-12-09.

## Intent
See what the system does: follow one request across gateway → services → RabbitMQ, read RED metrics per endpoint,
spot outbox lag and dead letters before users do, and read logs next to their trace.

## Decisions
- Spring Boot's native OpenTelemetry support (Micrometer Observation + OTLP export) in every Java service and the
  gateway — not the OTel Java agent (no jar in images, testable in ITs). Sampling 100 % in dev (`TRACING_SAMPLING`).
- Observation on RabbitTemplate + listeners (W3C `traceparent` in message headers) and on MongoDB commands.
- Logs: JSON (ECS) to stdout with `traceId`/`spanId`; the collector tails Docker logs → Loki. Correlation id stays.
- Outbox lag: `wovely.outbox.oldest.age` gauge (seconds) per relay/source; DLQ depth from RabbitMQ's built-in
  Prometheus endpoint (:15692).
- Compose profile `observability`: otel-collector, Tempo, Prometheus, Loki, Grafana (all pinned), provisioned
  datasources, dashboards (RED per service/endpoint, checkout success, outbox lag, DLQ depth, stock-outs) and alert
  rules (outbox lag > 30 s, 5xx > 1 %). Services export only when `OTEL_EXPORTER_OTLP_ENDPOINT` is set; without the
  profile nothing changes.
- Grafana on 127.0.0.1:3000 with credentials from `.env`.

## Tests
Unit: outbox gauge. IT: a trace id travels gateway → core → inventory (in-memory span exporter / propagated
`traceparent`), and core → RabbitMQ message header. CI: `promtool check rules`, dashboard JSON lint. Live check
against the stack (Tempo has the trace, Prometheus has the metrics). ADR 0012; diagrams deployment + C4 02.
