# Observability Stack Implementation Plan (PLAN.md 10.1)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Follow one request from the gateway through the services and RabbitMQ in Tempo, read RED metrics, outbox lag,
DLQ depth, checkout outcomes and stock-outs in Grafana, read logs next to their trace in Loki, and get alerts for outbox
lag and 5xx.

**Architecture:** The in-process part already exists (commit `32b1adb`): `wovely-common/observability`
(`ObservabilityDefaults` turns on OTLP export of traces, metrics and logs when `OTEL_EXPORTER_OTLP_ENDPOINT` is set;
Mongo command spans; Rabbit template/listener observation; Logback → OTLP appender), `OutboxMetrics` gauges registered in
every service, and the gateway's `traceparent` IT. This plan adds what is still missing: trace continuity across the
embedded outbox, two business counters, the Compose profile `observability` (OTel Collector → Tempo / Prometheus / Loki,
Grafana with provisioned datasources, dashboards and alert rules), CI checks, ADR 0012 and diagrams.

**Tech Stack:** Spring Boot 4 (Micrometer Observation, `spring-boot-starter-opentelemetry`), OTel Collector contrib,
Grafana Tempo, Prometheus, Grafana Loki (native OTLP ingest), Grafana; `promtool`, `jq`; Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-09-observability-design.md`

## Global Constraints
- Never commit (CLAUDE.md rule 1): every "commit" step = propose a Conventional Commit message and list its files.
- Without `OTEL_EXPORTER_OTLP_ENDPOINT` nothing leaves a process; `make up` (no profile) must behave exactly as today.
- Sampling from `TRACING_SAMPLING` (default `1.0`).
- Every new image pinned to an exact released tag, checked with `docker manifest inspect <image>:<tag>` before use:
  `otel/opentelemetry-collector-contrib`, `grafana/tempo`, `prom/prometheus`, `grafana/loki`, `grafana/grafana`.
- New host ports bind to `127.0.0.1` only. Grafana on `127.0.0.1:3000`; admin user/password from `.env`
  (`GRAFANA_ADMIN_USER`, `GRAFANA_ADMIN_PASSWORD`, `:?` required when the profile runs); anonymous access off.
- Config lives in `infra/observability/` (no secrets). Metric names: `wovely.outbox.pending`, `wovely.outbox.oldest.age`
  (existing), `wovely.checkout` (tag `outcome`), `wovely.stock.reservations` (tag `outcome`).
  In Prometheus these become `wovely_outbox_oldest_age_seconds`, `wovely_checkout_total`, `wovely_stock_reservations_total`.
- Alerts: `OutboxLagHigh`: `max by (outbox) (wovely_outbox_oldest_age_seconds) > 30` for 2 m;
  `High5xxRate`: 5xx share of `http_server_requests_seconds_count` per `service_name` > 1 % over 5 m, for 5 m.
- Logs go over OTLP (collector → Loki `/otlp`), not by tailing Docker logs. This replaces the spec's "collector tails
  Docker logs" (the appender is already in place and needs no Docker socket in the collector); ADR 0012 records why.
- No PII in span attributes or log attributes beyond what logs already contain; never put JWTs or the internal API key
  in span attributes (Spring's default HTTP observation doesn't, and nothing in this plan adds headers to spans).

## Review Focus
1. Outbox event appended outside any request (scheduler, migration) → no stored `traceparent`; the relay publishes
   with a fresh trace and never fails. Test in Task 1 (`eventWithoutTraceStartsANewOne`).
2. Old documents whose outbox events were written before this change (no `traceparent` field) → relay still publishes
   them. Same test in Task 1, fed a raw `Document` without the field.
3. Collector or Tempo down while the profile is off/on → services keep serving requests (export is async; failed
   batches are dropped). Live check in Task 4: stop `otel-collector`, run a checkout, expect 201.
4. Stock-out on the 2nd line of a multi-line order → counted once as `out_of_stock` in core, not as `error`;
   compensation still runs. Test in Task 2 (`stockOutOnSecondLineCountsOnce`).
5. Dashboard JSON with a datasource uid that doesn't exist → panels show "datasource not found". Task 3's lint step
   checks every panel's `datasource.uid` is one of the provisioned uids (`prometheus`, `tempo`, `loki`).

---

### Task 1: Trace continuity through the embedded outbox

A request that changes an order should be the parent of the `OrderStatusChanged` publish and of the notification
consumer, even though the relay publishes later from a scheduler.

**Files:**
- Modify: `backend/common/src/main/java/com/wovely/common/events/outbox/OutboxEvent.java`
- Modify: `backend/common/src/main/java/com/wovely/common/events/outbox/EmbeddedOutboxRelay.java`
- Create: `backend/common/src/main/java/com/wovely/common/observability/TraceContext.java`
- Modify: the beans that construct `EmbeddedOutboxRelay` (`backend/wovely/.../messaging/CoreOutboxRelay.java`,
  `backend/products/.../messaging/ModerationEventRelay.java`) to pass the `ObservationRegistry`
- Test: `backend/common/src/test/java/com/wovely/common/events/outbox/EmbeddedOutboxRelayTest.java` (+3),
  `backend/common/src/test/java/com/wovely/common/observability/TraceContextTest.java`,
  `backend/wovely/src/test/java/com/wovely/wovely/CoreOutboxIT.java` (+1),
  `backend/wovely/src/test/java/com/wovely/wovely/TracePropagationIT.java` (new)

**Interfaces (Produces):**
- `OutboxEvent` gains a last component `String traceparent` (nullable). `OutboxEvent.of(...)` keeps its signature and
  fills it from `TraceContext.currentTraceparent()`. Old stored documents without the field deserialize to `null`.
- `final class TraceContext`:
  - `static String currentTraceparent()`: W3C `00-<traceId>-<spanId>-<flags>` of the current OTel span
    (`io.opentelemetry.api.trace.Span.current().getSpanContext()`), or `null` when it isn't valid.
  - `static io.opentelemetry.context.Context parse(String traceparent)`: remote parent context via
    `W3CTraceContextPropagator.getInstance().extract(...)`; `Context.root()` for null/blank/malformed input.
- `EmbeddedOutboxRelay(MongoTemplate, RabbitTemplate)` stays. New constructor `(MongoTemplate, RabbitTemplate,
  ObservationRegistry)`. `send(Document)` runs inside `parse(event.traceparent).makeCurrent()`, so the RabbitTemplate
  observation (already on) creates the publish span as a child and injects `traceparent` into the message headers.

- [x] **Write failing tests.** `TraceContextTest`: `formatsTheCurrentSpan` (with an SDK `InMemorySpanExporter` tracer,
  inside a span → matches `00-[0-9a-f]{32}-[0-9a-f]{16}-01` and carries that span's ids), `nullOutsideASpan`,
  `parseOfGarbageIsRoot` (`"x"`, `""`, `null` → `Span.fromContext(ctx).getSpanContext().isValid()` false).
  `EmbeddedOutboxRelayTest`: `ofCapturesTheCurrentTrace`, `publishRunsUnderTheStoredTrace` (stored
  `traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"`; capture `Span.current()` inside the mocked
  `RabbitOperations.send` → trace id `4bf92f3577b34da6a3ce929d0e0e4736`), `eventWithoutTraceStartsANewOne` (raw
  `Document` without `traceparent` is sent and pulled, no exception).
- [x] Run `mvn -f backend/pom.xml -pl common test` → the new tests FAIL.
- [x] Implement `TraceContext`, the record field and the relay change; pass the registry in the two relay beans.
- [x] Run `mvn -f backend/pom.xml -pl common test` → PASS.
- [x] **IT.** `CoreOutboxIT#messageContinuesTheTraceOfTheChange`: save an `Order` with an `OutboxEvent` whose
  `traceparent` is the fixed value above, `awaitMessage(eventId)` → its `traceparent` header starts with
  `00-4bf92f3577b34da6a3ce929d0e0e4736-` and its span id differs from `00f067aa0ba902b7` (a new child span).
  Run `mvn -f backend/pom.xml -pl wovely -am verify -Dit.test=CoreOutboxIT` → PASS.
- [x] **IT, core → inventory.** New `backend/wovely/src/test/java/com/wovely/wovely/TracePropagationIT.java`
  (`AbstractMongoIT`): bind `MockRestServiceServer` to the application's `RestTemplate` bean (the shared one from
  `InternalHttpClientConfig`, observation on), expect `requestTo(".../reserve")` with header `traceparent` matching
  `00-4bf92f3577b34da6a3ce929d0e0e4736-[0-9a-f]{16}-01`, call `InventoryClient#reserve` under
  `TraceContext.parse(<fixed traceparent>).makeCurrent()` → PASS proves the trace id crosses core → inventory
  (together with the existing `GatewayRoutingIT` gateway → service test).
- [x] Update `docs/api/events.asyncapi.yaml`: message header `traceparent` (optional, W3C) on the core and products
  channels. `EventContractTest` must still pass.
- [x] Propose: `feat(notifications): carry the trace of a change through the outbox`

### Task 2: Business counters — checkout outcomes and stock-outs

**Files:**
- Create: `backend/wovely/src/main/java/com/wovely/wovely/services/CheckoutMetrics.java`
- Modify: `backend/wovely/src/main/java/com/wovely/wovely/services/OrderService.java` (`createOrder`, lines ~346–425)
- Modify: `backend/inventory/src/main/java/com/wovely/inventory/stock/StockLedger.java` (`reserve`)
- Test: `backend/wovely/src/test/java/com/wovely/wovely/services/OrderServiceTest.java` (+4),
  `backend/inventory/src/test/java/com/wovely/inventory/StockLedgerIT.java` (+2)

**Interfaces (Produces):**
- `@Component CheckoutMetrics(MeterRegistry)` with `void record(Outcome outcome)`; `enum Outcome { SUCCESS,
  OUT_OF_STOCK, INSUFFICIENT_FUNDS, REJECTED, ERROR }`, written as tag `outcome` lower-case on counter
  `wovely.checkout`. Mapping in `createOrder`: returned normally → `SUCCESS`; `ApiException` 409 from stock reservation
  → `OUT_OF_STOCK`; the wallet's insufficient-balance `ApiException` → `INSUFFICIENT_FUNDS`; any other 4xx
  `ApiException` (unverified email, bad product, own product) → `REJECTED`; anything else → `ERROR`. Record exactly once
  per call, then rethrow unchanged.
- `StockLedger` gets a `MeterRegistry` and counts `wovely.stock.reservations` with `outcome` = `reserved` |
  `insufficient` | `unknown_item` (404).

- [x] **Write failing tests** (`SimpleMeterRegistry`): `OrderServiceTest#successfulCheckoutCountsSuccess`,
  `stockOutOnSecondLineCountsOnce` (2nd reserve throws 409 → `out_of_stock` = 1, every other outcome 0, first line
  released), `walletDeclineCountsInsufficientFunds`, `unverifiedEmailCountsRejected`. `StockLedgerIT#
  reserveCountsReservedAndInsufficient`, `reserveOfUnknownItemCountsUnknown`.
- [x] Run `mvn -f backend/pom.xml -pl wovely -am test -Dtest=OrderServiceTest` → FAIL.
- [x] Implement `CheckoutMetrics`, wrap the body of `createOrder` (one try/catch around the existing code, no change
  to compensation), and the `StockLedger` counter.
- [x] Run `mvn -f backend/pom.xml -pl wovely -am test -Dtest=OrderServiceTest` and
  `mvn -f backend/pom.xml -pl inventory -am verify -Dit.test=StockLedgerIT` → PASS.
- [x] Propose: `feat(orders): count checkout outcomes and stock reservations`

### Task 3: Compose profile `observability` with provisioned Grafana

**Files:**
- Create: `infra/observability/otel-collector.yaml` — receivers `otlp` (http :4318, grpc :4317) and `prometheus`
  (scrapes `rabbitmq:15692` every 15 s, job `rabbitmq`, `/metrics/per-object` so per-queue depth exists);
  processors `memory_limiter`, `batch`; exporters `otlphttp/tempo` (`http://tempo:4318`), `otlphttp/loki`
  (`http://loki:3100/otlp`), `prometheus` (`:8889`, `resource_to_telemetry_conversion.enabled: true` so
  `service_name` becomes a label). Pipelines traces / metrics / logs. `health_check` extension on :13133.
- Create: `infra/observability/tempo.yaml` (single binary, local storage, OTLP receiver, 48 h retention),
  `infra/observability/loki.yaml` (single binary, filesystem, `allow_structured_metadata: true`, 7 d retention),
  `infra/observability/prometheus.yml` (scrape `otel-collector:8889` every 15 s; `rule_files: [/etc/prometheus/rules/*.yml]`),
  `infra/observability/rules/wovely-alerts.yml` (the two alerts from Global Constraints, `severity: warning`,
  `summary` annotations).
- Create: `infra/observability/grafana/provisioning/datasources/datasources.yml` (uids `prometheus`, `tempo`, `loki`;
  Tempo → Loki "logs for this span" by `trace_id`; Loki derived field `trace_id` → Tempo),
  `.../dashboards/dashboards.yml`, and dashboards in `infra/observability/grafana/dashboards/`:
  - `wovely-red.json`: request rate, error rate (5xx share), p50/p95/p99 latency
    (`histogram_quantile` over `http_server_requests_seconds_bucket`) by `service_name` and `uri`; variable `service`.
  - `wovely-business.json`: checkout success rate (`success` / all outcomes) and outcomes stacked; stock-out rate
    (`insufficient` / all reservations); outbox pending + oldest age per `outbox` with a 30 s threshold line; DLQ depth
    (`rabbitmq_detailed_queue_messages{queue=~".*\\.dlq"}`).
- Create: `scripts/observability/lint_dashboards.sh` — `jq` checks: every file parses, has `uid` and `title`, every
  panel `datasource.uid` ∈ {prometheus, tempo, loki}; exit 1 with the file and panel title otherwise.
- Modify: `docker-compose.yml` — services `otel-collector`, `tempo`, `prometheus`, `loki`, `grafana`, all with
  `profiles: ["observability"]`, healthchecks (collector `:13133`, Tempo/Loki `/ready`, Prometheus `/-/ready`,
  Grafana `/api/health`), named volumes, `restart: unless-stopped`; only Grafana publishes a port
  (`127.0.0.1:3000:3000`). Add `OTEL_EXPORTER_OTLP_ENDPOINT: ${OTEL_EXPORTER_OTLP_ENDPOINT:-}` and
  `TRACING_SAMPLING: ${TRACING_SAMPLING:-1.0}` to the `x-backend-env` anchor and to the gateway. RabbitMQ: the
  management image already serves `:15692`; nothing to publish.
- Modify: `.env.example` (`OTEL_EXPORTER_OTLP_ENDPOINT=` empty with a comment "set to http://otel-collector:4318 with
  make up-observability", `TRACING_SAMPLING=1.0`, `GRAFANA_ADMIN_USER=admin`, `GRAFANA_ADMIN_PASSWORD=` with "change me").
- Modify: `Makefile` — `up-observability` (`OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318 docker compose
  --profile observability up -d --build --wait`; help text names Grafana http://localhost:3000),
  `check-observability` (runs `promtool check config/rules` and `promtool test rules` in the pinned `prom/prometheus`
  image with `--entrypoint promtool`, `otelcol-contrib validate --config` in the pinned collector image, and the
  dashboard lint). `down` also stops profile services (`docker compose --profile observability down`).

- [x] Pin and verify the five image tags (`docker manifest inspect`).
- [x] Write a promtool unit test `infra/observability/rules/wovely-alerts.test.yml` first:
  `OutboxLagHigh` fires after 2 m at 31 s and not at 29 s; `High5xxRate` fires at 2 % and not at 0.5 %.
  Run `make check-observability` → FAIL (rules missing), then write the rules → PASS.
- [x] Write the collector, Tempo, Loki, Prometheus and Grafana configs and the two dashboards; run
  `make check-observability` → PASS (config, rules, rule tests, collector validate, dashboard lint).
- [x] `docker compose config -q` with and without `--profile observability` → no errors; `make up` alone starts no
  observability container (`docker compose ps --services | grep -c -E 'grafana|tempo|loki|prometheus|otel'` → 0).
- [x] Propose: `feat(docker): add opentelemetry collector with prometheus, grafana, loki and tempo`

### Task 4: CI, live verification, ADR 0012, diagrams, docs

**Files:**
- Modify: `.github/workflows/ci.yml` — job `observability`: checkout, `make check-observability`.
- Create: `docs/adr/0012-observability-otel-grafana.md` (context, decision: Boot-native OTel not the agent; OTLP
  logs not Docker tailing; one collector; profile-gated; alternatives: OTel agent, ELK, Jaeger; consequences:
  ~1.5 GB RAM extra with the profile, 100 % sampling only for dev, flag outboxes (stock/product/media) still start a new
  trace on publish because they keep no per-event record).
- Modify: `docs/diagrams/deployment/docker-compose.puml`, `docs/diagrams/c4/02-containers.puml` (profile-gated
  observability containers and OTLP flows), new `docs/diagrams/sequence/trace-propagation.puml` (browser → gateway →
  core → inventory, core outbox → RabbitMQ → notifications, all one trace id; collector → Tempo/Prometheus/Loki).
  Use the `plantuml-diagrams` skill; render with `make diagrams`.
- Modify: `PLAN.md` 10.1 → `[x]` with a "Done (date)" block (what landed, tests, left open, links to this plan and
  the spec); `CLAUDE.md` architecture block + commands (`make up-observability`, `make check-observability`, Grafana
  :3000); `README.md` run section.

- [x] Add the CI job; run the same `make check-observability` locally → PASS.
- [x] **Live check** (`make up-observability`, then `make seed` and one checkout via Postman or the SPA as `testuser`):
  - Tempo (Grafana Explore, or `curl` through the Grafana proxy API) has a trace with spans from `gateway`, `wovely`,
    `inventory` and the `notifications` listener sharing one trace id.
  - Prometheus: `wovely_checkout_total{outcome="success"} >= 1`, `wovely_outbox_oldest_age_seconds` present for
    every outbox, `rabbitmq_detailed_queue_messages` present, `up{job="rabbitmq"} == 1`.
  - Loki: `{service_name="wovely"} | trace_id != ""` returns lines; the Tempo → logs link opens them.
  - Both dashboards load without "datasource not found"; the alert rules show in Prometheus `/rules` as inactive.
  - `docker compose stop otel-collector`, run another checkout → 201; start it again.
  - Record what was checked (or what could not be run, and why) in the PLAN.md "Done" block.
- [x] Write ADR 0012, the diagrams, PLAN/CLAUDE/README updates; `make diagrams` renders without errors.
- [x] Full regression: `make test` and `mvn -f backend/pom.xml verify` (Docker) → PASS; report the counts faithfully.
- [x] Propose: `ci: validate prometheus rules and grafana dashboards` and
  `docs(diagrams): add adr 0012 and observability diagrams`.
