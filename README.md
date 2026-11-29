# Relay

Relay is a local integration and event processing platform built with Java and Spring Boot. It accepts validated order events, records independent destination requests in PostgreSQL, and exposes the accepted work through an inspection API. Its delivery engine and operational UI make asynchronous HTTP delivery, partial failure, retries and recovery inspectable.

**Current status: phase 9 complete and verified.** Relay accepts and validates events, atomically stores delivery intent, delivers to independent receivers, retries transient failures, recovers lost workers, and preserves failed work for idempotent replay. The operational dashboard now provides live overview counts, event search, destination delivery history, dead-letter replay and local receiver failure controls. Structured logs, traces and metrics are available, with optional Grafana/Prometheus/Tempo. Deterministic receiver timeouts, TCP fault tests and process-loss recovery are verified. A measured 1,000-event baseline delivered all 2,000 destination requests with one effect per key. See [phase9 evidence](outputs/phase-9-report.md) and [measured performance](outputs/phase-9-performance.md).

## Run locally

Requires Docker with Compose v2 or later, plus OpenSSL to generate local credentials. No host JDK or Node installation is needed for the container build. Initial image and dependency downloads require network access.

```sh
./scripts/setup-local.sh
docker compose --env-file deploy/.env -f deploy/compose.yaml up --build -d --wait
./scripts/smoke.sh
```

Open [Relay](http://localhost:8080). Use Local controls to submit an order or return503 from a receiver, then inspect Events and Dead letters to follow delivery and replay. The dashboard reads real API/ledger state. Credentials live in an ignored, owner-readable deploy/.env file. The setup script preserves an existing file. Ports bind to loopback.

| Component | Address | Purpose |
| --- | --- | --- |
| Relay | http://localhost:8080 | Dashboard, event/inspection APIs, system API, health and Prometheus endpoint |
| Inventory receiver | http://localhost:8081 | Independent inbox, effect ledger and readiness |
| Notifications receiver | http://localhost:8082 | Independent inbox, effect ledger and readiness |
| PostgreSQL | localhost:15432 | Shared local database server with separate service-owned schemas and roles |

Change port values in deploy/.env if another project uses these defaults. Internal service addresses remain stable. The database volume persists between normal stops. Changing passwords in the environment file does not change credentials already stored in an initialized database.

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml logs --tail=100
docker compose --env-file deploy/.env -f deploy/compose.yaml down
```

Normal shutdown preserves data. Do not remove the volume unless intentionally discarding the local database.

## Submit and inspect an event

With the stack running, submit the checked-in example:

```sh
curl -i http://localhost:8080/api/v1/events \
  -H 'Content-Type: application/cloudevents+json' \
  --data-binary @examples/order-created.json
```

A new event returns `202` and a receipt after the event and both destination intents commit. Inventory receives a prepared `POST /api/v1/reservations` request containing `orderId` and `items`; notifications receives a prepared `POST /api/v1/notifications` request containing the accepted envelope. The worker sends these frozen requests after acceptance.

Repeat the command to receive `200` with the original IDs and `duplicate: true`. Reusing the same `(source, id)` with different content returns `409`. JSON object order, whitespace, equivalent numbers, and top-level trace context do not change event identity semantics; array order and other content do. An accepted duplicate resolves before current schema and route validation, preserving its original requests. If a response is lost or storage returns `503`, retry the same identity and content.

| Endpoint | Implemented behavior |
| --- | --- |
| `POST /api/v1/events` | Validate and atomically record an order event and its destination intents. |
| `GET /api/v1/events?limit=20&offset=0` | List accepted receipts with bounded pagination. |
| `GET /api/v1/events/{eventId}` | Inspect an event and its per-destination delivery IDs/statuses. |
| `GET /api/v1/deliveries/{deliveryId}` | Inspect the stored request, versions, and stable idempotency key. |

Use the UUIDs in the submission response for detail requests. The [API guide](docs/api/README.md) covers supported CloudEvents attributes, payload bounds, errors and duplicate semantics; the [OpenAPI contract](docs/api/openapi.yaml) and [example event](examples/order-created.json) provide concrete requests. Input is limited to 256 KiB of uncompressed UTF-8 structured CloudEvents JSON and one supported order type. Schema URLs from events are never fetched.

## Build and verify from source

Install JDK 21 and Node 24, and ensure Docker is running for PostgreSQL Testcontainers tests. The Maven Wrapper downloads Maven 3.9.12; Node dependencies are locked.

```sh
./scripts/build.sh
```

This builds the dashboard, packages it into the Relay application, and runs backend verification against a real PostgreSQL container. A backend-only check is available with ./mvnw verify; run the dashboard build first when producing an application JAR with its UI. Docker image builds compile test sources but skip execution; they do not replace the test command.

Phase 1 checks exercise dependency interoperability, JSON Schema validation, HTTP response deadlines and size limits, disabled hidden retries/redirects, database migrations, readiness, and system status. Phase 2 adds preparation and PostgreSQL intake tests for the admission contract. The latest build passed 76 backend tests and four browser tests. Real downstream outage/recovery and process-loss recovery passed, including preserved due times and receiver idempotency. Consult the [project state](outputs/relay-plan/project-state.md) for executed evidence. Phase6 additionally verifies replay concurrency, rollback, immutable requests, restart persistence and actual receiver recovery.

Browser verification and installation instructions are in [dashboard/README.md](dashboard/README.md). The [phase 2 report](outputs/phase-2-report.md) records intake verification and current limitations; the [phase 1 report](outputs/phase-1-report.md) records the dependency baseline.

For frontend development, run npm ci and npm run dev from dashboard/. Vite serves on loopback port 5173 and proxies API requests to the Relay service on port 8080. The backend must be running to show operational data.

## Structure

- relay-app: Spring MVC intake/inspection APIs, JDBC persistence, static routing/preparation, local schemas, migrations, health/status and bounded HTTP transport.
- relay-adapter-api: framework-independent `RequestPreparer` and immutable `PreparedRequest` contracts; preparation performs no network I/O.
- demo-services: one fixture application run independently as inventory and notifications.
- dashboard: React/TypeScript operational UI, delivery investigation and local controls.
- deploy: pinned Docker images, Compose services and database initialization.
- docs/api and examples: the OpenAPI contract, usage guide and sample order event.
- outputs/relay-plan: architecture, research, roadmap and current project state.

Start with the [project state](outputs/relay-plan/project-state.md) and [architecture](outputs/relay-plan/architecture.md) for the boundaries and remaining work. Relay has no dependency on Nexus.

## Development boundaries

This is a local development MVP in progress. Durable intake is separate from receiver completion. The independent receivers now implement inbox/effect transactions and stable duplicate results. The bounded HTTP transport serves readiness probes, single-attempt delivery and local receiver controls. Distributed trace correlation is implemented. A caller deadline does not prove the receiver did no work, and cancelling an exchange cannot revoke a remote effect.

There is no exactly-once claim, eventual-delivery guarantee, cross-service transaction, event ordering guarantee or automatic retention policy. The active-delivery admission guard is approximate under concurrent distinct producers. PostgreSQL volume loss loses the ledger. A new producer ID can still encode duplicate business intent, and a producer's own database-to-Relay dual write remains its responsibility.

The selected dependency and image versions are pinned for repeatability. The service roles own separate PostgreSQL schemas but share a database server and failure domain. There is no public-hosting authentication or cloud infrastructure. The user authorizes commits and pull requests after each approved phase. Later implementation phases remain separately scoped.

## Phase 3 — delivery and independent receivers

Phase 3 adds single-attempt HTTP dispatch, transactional receiver inbox/effect ledgers, stable duplicate results and an order webhook normalizer. Compose enables the worker. Event and delivery APIs now expose live delivery state and last outcomes; phase8 now exposes them in the operational UI. See [adapter and receiver contracts](docs/adapters/README.md) and the [phase 3 report](outputs/phase-3-report.md). Earlier phase 2 descriptions above describe the intake foundation. Subsequent phases implemented retry scheduling, lease/crash recovery and replay.

## Phase 4 — ownership and crash recovery

Delivery ownership now uses lease tokens, durable attempt reservations, fenced completion and bounded recovery. UNKNOWN attempts remain visible through the history API. See [the phase 4 report](outputs/phase-4-report.md) and [ownership guide](docs/reliability/ownership.md). Run `python3 scripts/verify-phase4-crash.py` after building to verify an actual process kill after receiver commit and successful deduplicated recovery.

## Phase 5 — retries and isolation

Transient delivery failures now retry with persisted jittered schedules and supported Retry-After delays. Per-destination circuits and concurrency limits protect healthy services. Inspect `/api/v1/destinations` and delivery history for current state. See [phase5 report](outputs/phase-5-report.md) and [retry configuration](docs/reliability/retries.md). `python3 scripts/verify-phase5-retries.py` verifies recovery using the real local receivers. Earlier phase summaries describe their historical scope.

## Phase 6 — investigation and replay

Search `/api/v1/deliveries?status=DEAD_LETTER`, inspect paginated `/api/v1/deliveries/{id}/history`, and replay one failed destination with `POST /api/v1/deliveries/{id}/replays` using `requestId` and `expectedCycle`. Duplicate commands resolve the same receipt even after success; original requests/receiver keys and successful siblings remain unchanged. See [replay contract](docs/reliability/replay.md), [OpenAPI](docs/api/openapi.yaml), and [phase6 evidence](outputs/phase-6-report.md).

`python3 scripts/verify-phase6-replay.py` checks actual outage, dead-letter persistence, concurrent replay and recovery locally. It creates synthetic records and restores the services. The replay UI is implemented in phase8; broader observability is implemented in phase7.

## Phase 7 — observability and operational controls

Trace events across queued delivery and independent receivers, inspect replay links, and monitor committed transitions, throughput, queue age, latency and circuit state. `/api/v1/overview` reports durable totals; an approximate high-water guard limits new intake without blocking accepted duplicates. The optional Prometheus/Grafana/Tempo stack runs locally and its failure does not prevent delivery.

See the [observability guide](docs/observability/README.md) for startup, queries, trace lookup and limits, and [phase7 evidence](outputs/phase-7-report.md) for tests and runtime checks. `python3 scripts/verify-phase7-observability.py` verifies the optional stack, actual replay traces and telemetry failure isolation. The operational event/replay UI is implemented in phase8.

## Phase 8 — operational dashboard

Event search, destination delivery filters, attempt/lifecycle/replay history, preserved request inspection, per-delivery replay and receiver HEALTHY/503 controls are available in the SPA. Pending intake/replay commands retain retry identity across reload; stale reads disable new replay actions. The live browser test proved real503 exhaustion and recovery with unchanged successful sibling history and one effect per receiver. See [dashboard operations and tests](dashboard/README.md) and [phase8 report](outputs/phase-8-report.md). Phase9 expanded faults and measurements are now verified; phase10 final handoff remains pending approval.

## Phase 9 — deterministic faults and measured recovery

Local controls can delay before commit or commit a new receiver effect and delay its response beyond Relay's deadline. Identical retries return the existing result promptly. PostgreSQL/receiver integration tests, Toxiproxy network cases and a real SIGKILL check prove UNKNOWN outcome handling, preserved pending work, receiver restart deduplication and healthy-destination isolation. No new runtime service or schema migration was needed.

```sh
python3 scripts/verify-phase9-faults.py
python3 scripts/benchmark-local.py
```

Run these sequentially against the local stack. Fault verification restores healthy receivers and preserves evidence; the workload retains its records. At five offered events/s, the 1,000-event baseline recorded p95 acceptance 44 ms and both-destination completion 293 ms, with all 2,000 deliveries acknowledged and 1,000 effects per receiver. These are measurements at the documented load, not maximum capacity. See the [fault/workload guide](docs/reliability/fault-verification.md), [phase9 report](outputs/phase-9-report.md) and [performance report](outputs/phase-9-performance.md).
