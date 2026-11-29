# Observability and operational controls

Relay provides persisted trace correlation, attempt and receiver spans, structured delivery logs, Micrometer metrics, durable queue totals and a bounded intake guard. The core four-service runtime works without monitoring servers. This is a local, single-instance MVP; the [event operations UI](../../dashboard/README.md) is served by Relay.

## Start the optional local stack

Build/start the core stack as described in the root README. Add the optional Compose overlay and profile:

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml -f deploy/compose.observability.yaml --profile observability up --build -d --wait
```

| Tool | Local address | Purpose |
| --- | --- | --- |
| Relay dashboard | http://localhost:8080 | Event/delivery operations and dependency health |
| Durable overview | http://localhost:8080/api/v1/overview | Authoritative PostgreSQL counts and queue age |
| Grafana | http://localhost:3000/d/relay-reliability/relay-reliability | Provisioned reliability dashboard, local anonymous Editor (enables Explore) |
| Prometheus | http://localhost:9090 | Scrapes all three applications every five seconds |
| Tempo | http://localhost:3200/ready | Local trace store; query through Grafana Explore |

Ports can be overridden with GRAFANA_PORT, PROMETHEUS_PORT and TEMPO_PORT in deploy/.env. Host bindings are loopback. OTLP port4318 is internal to the Compose network. No cloud account, broker, collector or external log store is required. Grafana enables anonymous Editor access on loopback so Explore is available, and creates no initial administrator; dashboard/data-source changes belong in the local provisioning files. Tempo uses a writable local named volume and runs as root inside its container for that volume; the application containers remain unprivileged. These settings are for local development.

The overlay enables trace export on Relay and both receivers. It adds no application startup dependency on monitoring services. Merely enabling a profile on the base file does not enable exporters: include both files. To return to the core runtime while preserving all volumes:

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml -f deploy/compose.observability.yaml --profile observability stop grafana prometheus tempo
docker compose --env-file deploy/.env -f deploy/compose.yaml up -d --wait
```

The base startup recreates application containers with export disabled. Do not use volume-deleting commands to stop monitoring.

Prometheus3.16.0, Grafana13.3.2 and Tempo3.1.1 are pinned by multi-platform digest, with arm64 execution verified locally. Tempo explicitly uses `-target=all` and local storage: its monolithic mode does not need Kafka. The Java modules use the existing Boot4.2.0 OpenTelemetry starter and BOM-managed OTel1.68.0. [Spring tracing configuration](https://docs.spring.io/spring-boot/reference/actuator/tracing.html), [Tempo deployment modes](https://grafana.com/docs/tempo/latest/configuration/), [Prometheus releases](https://prometheus.io/download/), [Grafana provisioning](https://grafana.com/docs/grafana/latest/administration/provisioning/).

## Follow an event and a replay

1. Submit an event using the canonical or order webhook API.
2. Read its delivery history. Every new reserved attempt includes nullable `trace_id` and `span_id`; `ownership.trace_id` identifies the current cycle's context.
3. In Grafana, select **Explore → Relay Tempo → Trace ID**, paste the trace ID, and run the query. The trace contains `relay.accept`, `relay.delivery.attempt`, HTTP server spans and `relay.receiver.accept` from the independent receiver processes.
4. Inspect attributes `relay.event.id`, `relay.delivery.id`, `relay.attempt.id`, `relay.destination`, `relay.cycle`, and `relay.outcome` on the attempt. The receiver span includes its stable key and effect ID.
5. After a manual replay, the new `relay.replay` span links to the original event's acceptance span. New-cycle attempts descend from that replay context. Previous attempts keep their original references.

A valid CloudEvents envelope traceparent takes precedence for the acceptance span; otherwise it descends from the HTTP server context (or starts a new trace). OTel validates W3C context. Trace state is persisted separately from event identity. Producer duplicates never replace the original stored trace context. The webhook retains its existing semantic identity rules.

V6 stores original acceptance context on the event, current-cycle context on the delivery, attempt trace/span IDs at reservation, and the replay trace ID with its operation receipt. Worker threads restore the context explicitly after the database boundary. No span remains open through retry backoff or operator delay. Replay links to the original context while remaining in the operator request's trace. With a fresh operator context this is a new trace; callers can intentionally supply another parent context.

Frozen body bytes, business headers, receiver key and preparation versions stay unchanged. W3C `traceparent` and `tracestate` are runtime transport metadata and change per attempt; the worker replaces those headers and does not forward baggage from stored headers. Adapter implementations must reserve these names for the runtime. Historical rows created before V6 have null context; no fabricated trace is backfilled. A replay of a legacy row creates new context but has no original link.

Sampling defaults to 100% for locally created roots, while honoring an upstream unsampled parent. A trace ID can exist without an exported trace. Span export is best effort through the SDK's bounded asynchronous batch processor: queue512, batch128, one-second schedule, one-second connect/two-second request timeout. Export errors and queue overflow can lose telemetry. They do not alter delivery status or roll back committed work. Traces are not the authoritative audit ledger.

## Structured logs

All three applications write JSON to stdout. Intake logs the committed event ID; reserved/started/completed attempts include event, delivery, attempt, cycle, trace and span IDs. Claim/recovery entries include delivery/attempt/cycle even when no span is active. Receiver acknowledgement logs include trace/span, stable key and effect ID after its transaction commits. Replay acceptance logs identify the operator request and cycle. Payloads, credentials and response bodies are not logged.

Delivery transition counters and logs execute only after commit. A rolled-back reservation must not appear as a committed transition. MDC fields are restored when a virtual-thread attempt closes. Docker rotates application logs at10MB with three files per container. Logs and process counters are diagnostic, not durable accounting.

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml logs --no-log-prefix relay inventory notifications
```

Filter the resulting JSON by a delivery or trace ID. There is no Loki/log indexing service in this scope.

## Metrics and durable totals

`GET /api/v1/overview` reads a repeatable-read snapshot of events, deliveries by state/destination, attempts and replay operations. Active means PENDING, RETRY_WAIT or IN_FLIGHT. Oldest active age is measured from original delivery creation, including earlier cycles; empty active sets have age0. Attempt totals count reservations, not exact network calls. Database failure produces503, never empty success data. Counts survive restart.

Prometheus scrapes `/actuator/prometheus` on each application. Relay refreshes ledger gauges from PostgreSQL every five seconds (`relay.observability.refresh-ms`). Scraping does not issue database queries. Two scheduler threads keep the periodic gauge refresh from serializing with the worker poll. Failed refresh sets `relay_ledger_available` to0 and ledger values toNaN; the last successful `relay_ledger_observed_timestamp` remains available. Use the fresh overview API for exact current investigation.

| Prometheus metric | Meaning |
| --- | --- |
| relay_intake_total | Committed new/duplicate event receipts; process counter |
| relay_api_errors_total | API errors by bounded status/category, including capacity |
| relay_dispatches_total | Calls entering the transport, not proof of remote effects |
| relay_attempt_results_total | Observed attempt outcomes, with persisted=true/false |
| relay_dispatch_duration_seconds | Transport/adapter elapsed time by destination/outcome |
| relay_dispatch_timeouts_total | Observed timeout count |
| relay_delivery_latency_seconds | Original creation to acknowledged completion, including retries/replay |
| relay_queue_wait_seconds | Reservation delay after the stored next due time |
| relay_delivery_transitions_total | Committed state transitions including retries and circuit deferrals |
| relay_replays_total | Committed new/duplicate replay receipts |
| relay_destination_circuit | One-hot state per configured destination |
| relay_destination_inflight / capacity | Local task occupancy/limit |
| relay_capacity_deferrals_total | Poll slots skipped for lack of local capacity |
| relay_deliveries | Persistent delivery state counts by bounded destination bucket |
| relay_ledger_records | Persistent event/delivery/attempt/replay totals |
| relay_queue_oldest_age_seconds | Oldest active age per destination bucket |

Labels never contain event/delivery/attempt IDs, producer identities, URLs or exception messages. Configured destinations are inventory/notifications; historical unknown destinations aggregate under other. Transition/outcome labels are bounded. Built-in HTTP metrics use route templates. Latency histograms and counters reset on process restart; dashboard rate panels need scrape samples before showing data. Ledger gauges are database observations, not counters.

Useful queries:

```promql
sum by (status) (relay_deliveries)
sum by (destination) (rate(relay_dispatches_total[1m]))
sum by (destination) (rate(relay_delivery_transitions_total{kind="RETRY_SCHEDULED"}[1m]))
histogram_quantile(0.95, sum by (le,destination) (rate(relay_dispatch_duration_seconds_bucket[5m])))
relay_destination_circuit{state="OPEN"}
relay_ledger_available
```

## Admission and readiness

`relay.admission.max-active-deliveries` (environment RELAY_ADMISSION_MAX_ACTIVE_DELIVERIES) defaults to10000 and accepts2–10000000. A new event whose fan-out would exceed the observed active count is rejected with503 CAPACITY_EXCEEDED. The tentative event and every delivery are rolled back. Retrying an accepted producer identity resolves before the guard, even at capacity. The same applies to the order webhook.

This is an approximate high-water guard, not a serialized global quota: simultaneous distinct producers can overshoot. It bounds new admission pressure, not retained historical storage. Manual replay can reopen retained work at capacity so operators can recover existing deliveries. Active attempts and maintenance keep running while admission is restricted.

Readiness continues to include the database; liveness does not. Downstream or monitoring outages do not make Relay unready, because it must retain accepted work and support investigation. Body/response limits and request deadlines from earlier phases remain enforced. No automatic event/history/inbox purge was added. Prometheus retention is three days/512MB; Tempo uses its pinned-version local retention defaults. Disk usage still needs observation for a long-running installation.

## Verification

`ObservabilityIntegrationTest` verifies persisted parent context, replay links, stable old attempt references, full-queue duplicate resolution, concurrent duplicate admission, capacity rollback, unavailable gauges, metric label bounds, and committed structured logs. The existing reliability suite remains required.

`python3 scripts/verify-phase7-observability.py` exercises actual three-service traces in Tempo, a real outage/dead letter/replay link, Prometheus and Grafana data queries, delivery while telemetry storage is stopped, telemetry recovery, and durable totals/history across Relay restart. It creates synthetic records and restores the optional stack in finally. Run it after building with the optional overlay. See outputs/phase-7-report.md for actual results and limitations.
