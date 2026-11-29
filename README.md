# Relay

Relay is a resilient integration and event processing platform built with Java, Spring Boot and PostgreSQL. It accepts order events, prepares requests for independent services, and delivers them asynchronously. When a receiver fails, Relay preserves the work, schedules bounded retries, and exposes the delivery history and recovery controls in an operational dashboard.

A focused, functional MVP: one application, two small receiver simulators, and a durable delivery ledger. Runs locally without a cloud account. Independent of the Nexus project.

![Relay operational controls](outputs/phase9-controls.png)

## What it demonstrates

- **Durable acceptance:** schema validation, deterministic transformation and atomic fan-out; identical producer retries resolve the original receipt.
- **Reusable integration contracts:** pure request preparation and single-attempt delivery interfaces, REST and JSON webhook adapters, inbound order webhooks, and an independent example adapter.
- **Failure recovery:** leased ownership, fenced updates, persisted retry schedules with jitter, request deadlines, destination circuit breakers and bounded concurrency.
- **Inspectable dead letters:** per-destination attempts, unknown outcomes, immutable requests, and idempotent replay commands that preserve the receiver key.
- **Receiver idempotency:** an inbox and simulated effect committed in one transaction, including recovery after a committed effect's acknowledgement times out.
- **Operations:** event search, delivery history, replay and real receiver fault controls; structured logs, correlated traces, Prometheus metrics and optional Grafana/Tempo.

The [architecture and sequence diagrams](docs/architecture.md) explain the transaction boundaries. The [reliability contract](outputs/relay-plan/architecture.md) specifies ownership, delivery semantics and limitations.

## Run locally

Prerequisites: Docker with Compose v2 and OpenSSL. The container build needs no host Java or Node installation. Initial dependency and image downloads need network access. Commands below run from the project root.

```sh
./scripts/setup-local.sh
docker compose --env-file deploy/.env -f deploy/compose.yaml up --build -d --wait
./scripts/smoke.sh
```

Open [Relay](http://localhost:8080). Local controls can submit an order and set either receiver to healthy, HTTP 503, timeout before commit, or commit then timeout. Inspect Events and Deliveries to follow the actual attempts. Restore the receiver to healthy and replay terminal failures from Dead letters. Restoring health alone does not replay a dead letter.

| Component | Default local address |
| --- | --- |
| Relay dashboard and API | http://localhost:8080 |
| Inventory simulator | http://localhost:8081 |
| Notifications simulator | http://localhost:8082 |
| PostgreSQL | localhost:15432 |

Ports bind to loopback. `setup-local.sh` generates ignored, owner-readable `deploy/.env` credentials and preserves an existing file. Change ports there if needed; for smoke checks, also set `RELAY_URL`, `INVENTORY_URL` and `NOTIFICATIONS_URL` to the chosen addresses. See [deployment configuration](deploy/README.md) and the [runbook](docs/operations/README.md) for persistence, shutdown and troubleshooting.

Optional monitoring:

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml -f deploy/compose.observability.yaml --profile observability up --build -d --wait
```

[Grafana](http://localhost:3000/d/relay-reliability/relay-reliability) provides metrics and trace lookup. The [observability guide](docs/observability/README.md) covers queries, ports and exporter behavior. Include the overlay on later `up` commands to retain tracing configuration.

## Submit an event

```sh
curl -i http://localhost:8080/api/v1/events \
  -H 'Content-Type: application/cloudevents+json' \
  --data-binary @examples/order-created.json
```

New acceptance returns `202` after the event and both destination intents commit. It does **not** mean the receivers have completed. Use the returned event/delivery UUIDs with the inspection API or dashboard. Repeat the same request for `200` and the original receipt; changed content under the same `(source, id)` returns `409`. Reuse the identity and content after an uncertain response.

The supported CloudEvents subset contains one versioned order type and JSON data, limited to 256 KiB. Inventory receives a transformed reservation request; notifications receives the canonical envelope. See the [API guide](docs/api/README.md), [OpenAPI](docs/api/openapi.yaml), [order example](examples/order-created.json) and [adapter development guide](docs/adapters/README.md).

## Build and verify

For source development, install **JDK 21**, **Node 24**, and Docker. The Maven Wrapper pins Maven 3.9.12; npm dependencies use a committed lockfile.

```sh
./scripts/build.sh
# Install the matching browser once; Linux may require --with-deps.
dashboard/node_modules/.bin/playwright install chromium
npm --prefix dashboard run test:e2e
```

The build compiles the dashboard, packages it in the JAR, and runs backend tests with real PostgreSQL and test-only Toxiproxy containers. Browser tests exercise UI behavior against intercepted API responses. [Testing instructions](docs/testing.md) distinguish those checks from live integration verification. [CI](.github/workflows/ci.yml) runs the build, browser checks and packaged Compose smoke check on pull requests and main pushes.

With the local stack running and no active deliveries, optional live checks are:

```sh
python3 scripts/verify-phase9-faults.py
python3 scripts/benchmark-local.py
```

Run them sequentially. The fault verifier restarts services and retains synthetic data; the workload retains its records too. See [fault verification](docs/reliability/fault-verification.md) before running them against an installation containing work you are investigating.

The phase 9 baseline accepted **1,000 events at 5 offered events/s**, delivered all **2,000 destination requests**, and recorded **1,000 effects per receiver**. Acceptance p95 was **44 ms**; completion of both destinations p95 was **293 ms**. This measures the documented load, not maximum capacity. [Hardware, methodology, measurements and limits](outputs/phase-9-performance.md).

## Design choices and limits

PostgreSQL holds events, delivery intent, leases, schedules and history; network calls happen outside its transactions. This keeps the MVP's recovery protocol visible without a broker or separate scheduler service. Libraries provide JSON Schema validation, HTTP transport, circuit breakers, telemetry and test infrastructure. [Research and alternatives](outputs/relay-plan/research.md) explain why Kafka, Camel and cloud deployment were deferred.

Delivery attempts have at-least-once behavior with bounded retries and preserved dead letters. There is no universal exactly-once, ordering, eventual-success or cross-service transaction guarantee. Participating receivers prevent duplicate effects only while their inbox/effect records are retained. A new producer ID can encode duplicate business intent, and the producer's own database-to-Relay dual write remains unresolved.

This is a single-instance local MVP. Circuit state and capacity are process-local; admission is approximate under concurrency. Services own separate schemas but share a PostgreSQL server and failure domain. Volume loss loses data; automatic retention and backup/restore tooling are outside scope. Authentication, tenancy and public hosting are deferred. Telemetry is best effort; the database history is authoritative.

## Repository guide

| Path | Purpose |
| --- | --- |
| `relay-app/` | API, routing, JDBC ledger, dispatch/recovery and operations |
| `relay-adapter-api/` | Framework-independent preparation and delivery interfaces |
| `demo-services/` | Independent inventory/notification processes with transactional inboxes |
| `examples/adapter-example/` | External adapter contract example and tests |
| `dashboard/` | React/TypeScript operational UI and Playwright tests |
| `deploy/`, `scripts/` | Local runtime, credential setup and verification tools |
| `docs/` | Architecture, API, extension, reliability, testing and runbook |
| `outputs/` | Research, roadmap and phase verification evidence |

Start development with the [current project state](outputs/relay-plan/project-state.md). Historical phase reports retain the scope and evidence from each milestone. **No project license has been selected**; publication does not by itself grant an open-source license. Dependency licenses remain their respective owners' terms.
