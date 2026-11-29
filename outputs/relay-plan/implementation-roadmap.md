# Relay implementation roadmap

Status: chunks 1–10 completed and locally verified. The user deprioritized interview rehearsal and authorized committing verified work, pushing a phase branch and opening a PR against main. Earlier phase descriptions below are historical milestone scope, not statements that later features are still missing.

The sequence first establishes a vertical slice, then proves crash and duplicate handling, then adds the operational experience. A chunk is complete only when its exit evidence exists and project-state.md records the result. Write documentation alongside each behavior rather than postponing all explanation to the end.

## Chunk 1 Foundation and dependency compatibility

**Completed November 28, 2026.** Clean Java/frontend build; 9 backend tests; 4 browser tests; live production dashboard; four healthy Compose services; schema isolation, receiver outage/recovery, and persistent full-stack restart verified. Exact versions and evidence are recorded in [the phase 1 report](../phase-1-report.md).

**Depends on:** approval. **Size:** small. Establish the Maven modules, Java baseline, pinned Spring/dependency graph, minimal SPA, migrations, and four-service Compose topology. This is the first point at which code, dependencies, and containers are created.

Verify Boot/Jackson/CloudEvents/networknt/Resilience4j/Micrometer alignment, supported container architectures, and the HTTP client's total timeout behavior. Use BOMs and lockfiles. Resolve a real PostgreSQL Testcontainers connection and Flyway migration. Keep an explicit record of selected versions and why any researched candidate changed.

**Exit evidence:** a clean local build, one database integration smoke check, health endpoint, static UI shell, and repeatable Compose startup. No business/reliability guarantees yet. Document prerequisites and expected ports. Do not initialize Git.

## Chunk 2 Canonical intake and atomic fan-out intent

**Completed and verified November 28, 2026.** Canonical structured-JSON intake, strict local schemas, static versioned routes, a framework-independent pure preparation contract, inventory/notification request preparation, V2 event/delivery persistence, duplicate/conflict handling, inspection APIs and structured errors are present. The [API guide](../../docs/api/README.md), [OpenAPI contract](../../docs/api/openapi.yaml), and [sample order](../../examples/order-created.json) document the implemented boundary. All deliveries remain `PENDING`; no business dispatch or receiver effect is implemented.

**Executed evidence:** `scripts/build.sh` passed the clean frontend/backend build and 28 backend tests (15 intake, 4 routing, 9 foundation), with zero failures/errors/skips. Four Playwright dashboard tests passed. Container image build and V1-to-V2 Compose upgrade passed with all four services healthy. Live API checks passed for acceptance, duplicates/conflicts, validation/query errors, request inspection and exact packaged OpenAPI bytes. The OpenAPI 3.1 document and actual receipt/delivery responses passed schema validation. Complete-stack stop/start preserved receipt identity, timestamps, delivery IDs, versions, keys, states and stored request-body hashes; duplicate intake still resolved to the original event. The production SPA showed actual intake/migration 2 status with no page errors. See [the phase 2 report](../phase-2-report.md).

**Depends on:** 1. **Size:** medium. Define the event schema, static destination/route configuration, pure preparation interface, persistence records, receipt/status API, and structured errors. Accept one order event type through canonical HTTP input. Store immutable prepared requests and all destination intents in one transaction.

**Exit evidence:** valid submission returns 202 only after commit; malformed/invalid/oversized/unroutable input is rejected; concurrent identical submissions create one event and one delivery per target; identity reuse with different content conflicts; rollback produces no partial fan-out; DB outage produces no false receipt. A duplicate accepted before a schema/route change still resolves to the original receipt. Provide an OpenAPI contract and example requests.

## Chunk 3 Adapter extension and healthy independent services

**Completed and verified.** Single-attempt dispatch, independent transactional receiver effects, webhook normalization, extension example and contracts are implemented. Clean build: 32 tests; browser suite: four tests. Runtime checks proved both receiver deliveries, duplicate/conflict behavior, rollback, restart persistence and partial failure. See [phase 3 report](../phase-3-report.md).

**Depends on:** 2. **Size:** medium. Extend the existing pure webhook/inventory preparation with single-attempt delivery, implement the external order webhook normalizer, and add business endpoints to the independent inventory/notification shells. Add a minimal single-worker happy-path dispatch to demonstrate the vertical slice; fault-tolerant worker behavior follows in chunk 4. Before dispatch begins changing delivery state, replace phase 2's constant aggregate event status with a value derived from the event's deliveries.

Both fixtures must persist an idempotency inbox and their visible effect in the same transaction. Inventory records a reservation; notifications record that an order was received, without claiming fulfillment. The adapter API exposes preparation and a single attempt, without scheduler or database dependencies.

**Exit evidence:** one order yields two different valid target requests and one effect at each receiver. Concurrent identical requests and receiver restart preserve deduplication; mismatched requests under the same key fail clearly. Add a small separate example adapter module and contract tests proving extension without dispatcher changes. Document the receiver idempotency contract.

## Chunk 4 Durable ownership and crash recovery

**Completed and verified.** 41 passing Maven tests including nine PostgreSQL ownership tests. Actual JVM loss after receiver commit recovered as UNKNOWN then ACKNOWLEDGED under the same key with one receiver effect. Future due timestamps survived restart without early reservation. Explicit SQL guards and bounded transactions passed the custom-worker go/no-go checkpoint. See [phase4 report](../phase-4-report.md).

**Depends on:** 2 and 3. **Size:** large; highest-risk checkpoint. Replace the minimal loop with bounded per-target claiming, lease recovery, atomic attempt reservations, token-guarded completion and persisted history. Use short SQL transactions and no network I/O inside them. Implement expiry/recovery scans covering removed destinations too.

**Exit evidence:** real PostgreSQL tests prove competing claims, crash-before-send recovery, unknown outcomes, stale-reservation rejection, stale-completion rejection, preserved due times across restart, and missing-configuration termination. Inject faults at specific persistence/dispatch boundaries rather than relying on timing luck.

**Checkpoint:** if this cannot remain a small, understandable protocol, reconsider db-scheduler and record the revised decision before continuing. Do not build an unbounded custom workflow engine. Update the reliability contract to match tested behavior.

## Chunk 5 Retries and destination isolation

**Completed and verified.** Persistent jitter/Retry-After scheduling, bounded budgets, per-destination breakers/capacity, graceful shutdown and state inspection are implemented. 58 backend and four browser tests passed. Real downstream outage/recovery and process-loss regression passed. See [phase5 report](../phase-5-report.md).

**Depends on:** 4. **Size:** medium to large. Add classified retry policy, persisted exponential jittered scheduling, Retry-After handling, dispatch/age budgets, Resilience4j circuit breakers, request deadlines, capacity guards and graceful shutdown.

**Exit evidence:** 503/timeout recovers when transient; permanent errors go terminal; Retry-After never causes an early retry; open-circuit deferrals do not consume dispatch budget; a deadline still creates a dead letter; half-open probing is bounded; slow/broken inventory cannot starve notifications. Policy tests use injected time and seeded randomness. Telemetry distinguishes reservation, dispatch, deferral, timeout and unknown outcome.

## Chunk 6 Dead-letter investigation and replay API

**Completed and verified November 28, 2026.** Paginated delivery search/history and transactional replay with global request identity, cycle guards, frozen request/key retention and audit are implemented. All 69 backend tests and 4 browser tests passed. Real dead-letter restart, eight concurrent identical replay calls, receiver recovery, sibling isolation and post-success receipt persistence passed. V5 upgrade preserved existing delivery snapshots. See [phase6 report](../phase-6-report.md).

**Depends on:** 5. **Size:** medium. Add paginated filters, detailed delivery history, replay operations with idempotent request IDs, original-request retention, and guarded cycle transitions. Replaying a delivery must preserve the receiver key and leave successful siblings untouched.

**Exit evidence:** dead letters survive restart; two simultaneous replay commands produce one active cycle; retrying a replay API request after its response was lost returns the same operation even after success; a new replay of an active or delivered item is rejected; old attempt history remains visible. Verify configuration and transformation changes cannot silently alter a replayed operation.

## Chunk 7 Observability and operational controls

**Completed and verified November 28, 2026.** V6 context/reference persistence, attempt/receiver spans and replay links, structured correlation logs, bounded-label metrics, durable overview/gauges, approximate admission guard and optional pinned monitoring stack are implemented. All 76 backend tests and four browser regression tests passed; the affected worker/observability suites also passed after scheduler isolation. Live traces, linked replay, Grafana/Prometheus queries, telemetry outage/recovery and restart totals passed. Grafana metrics/Explore views were browser-verified. See [phase7 report](../phase-7-report.md).

**Depends on:** 5; can overlap 6 once status contracts stabilize. **Size:** medium. Add structured logs, persistent trace context, attempt spans and HTTP propagation, Micrometer metrics, readiness, bounded payload/response handling, and admission high-water behavior. Provision Prometheus, Grafana and Tempo in an optional Compose profile.

**Exit evidence:** a submitted event is traceable from intake through delivery and receiver; replay links to its original context; Grafana shows throughput, failures, queue age, latency and circuit state. IDs do not appear as metric labels. Failure of telemetry storage does not block delivery. Queue/history totals remain correct after Relay restart. Document operational queries and troubleshooting paths.

## Chunk 8 Operational dashboard and interactive controls

**Completed and verified.** Operational views, event search/pagination, saved-command replay and local controls are implemented. Clean build passed81 backend tests; final browser suite passed11 and affected API suite passed3. Live browser-driven503 exhaustion/recovery preserved the immutable request/key, successful sibling history and one effect per receiver. See [phase8 evidence](../phase-8-report.md). Basic HEALTHY/503 controls are included here to support the principal UI recovery journey. Expanded delayed/commit-response-loss faults remain chunk9.

**Depends on:** API contracts from 6 and 7. **Size:** medium to large. Build overview, destination status, event search, per-delivery timeline, dead-letter/replay flow, and demo panel. Serve the SPA from Relay; poll rather than introducing a streaming UI protocol.

**Exit evidence:** the user can submit an order, find each destination outcome, inspect a retry/error, restore the receiver, and replay a failed delivery from the UI. Show replay eligibility and result per item. Test keyboard access and loading/empty/error states. A small Playwright suite verifies the principal journey. No mock counters or simulated delivery state in the dashboard.

Frontend presentation can start after chunk 3 using the approved API contract, but the dashboard is not accepted until it works with the real engine. Do not allow parallel work to invent incompatible status semantics.

## Chunk 9 Fault demonstration and bounded performance work

**Completed and verified.** Four real receiver modes, transaction-winner-only response delay, Toxiproxy latency/disconnection tests and live receiver/Relay restart checks are implemented. The clean build passed86 backend tests and the browser suite passed13. Live verification preserved original requests/keys, successful siblings and one receiver effect per key. The 1,000-event/5events-per-second baseline reconciled all2,000 delivered rows and1,000 effects per receiver, with p95 acceptance44ms and event completion293ms. Sampled pool/queue behavior and query plans did not justify tuning at this load. See [phase9 evidence](../phase-9-report.md), [measured baseline](../phase-9-performance.md) and [fault contract](../../docs/reliability/fault-verification.md).

**Depends on:** 6–8. **Size:** medium. Finish deterministic simulator modes: healthy, 503 before commit, delay beyond the client deadline, and commit then lose/delay the response. Add Testcontainers/Toxiproxy network cases, a real process restart scenario, and repeatable fault-verification commands. Fault controls call real fixture behavior; they never assign Relay statuses directly.

Commit-then-response-failure applies only to the first response for each new delivery key; a duplicate returns its persisted result promptly. Mode changes preserve the receiver's inbox and effect ledger. Expose request counts separately from effect counts.

**Exit evidence:** exercise the functional failure/recovery cases in [demo-and-acceptance.md](demo-and-acceptance.md); show one receiver effect despite duplicate dispatch; kill/restart Relay with pending work and recover it; preserve receiver deduplication across restart. Use a fixed sample size and bounded waits for reproducibility. An interview walkthrough, presentation script or rehearsal is not required.

Run a bounded baseline such as 1,000 small events at a stated offered rate, recording hardware, versions, payload size, concurrency, queue growth, throughput and p50/p95 latency. This is a measurement workload, not a promised throughput result. Inspect query plans and pool/queue behavior, optimize demonstrated bottlenecks only, and rerun only when a change justifies it. Account for every accepted delivery as pending, in flight, delivered, or dead-lettered; reconcile receiver effects separately.

## Chunk 10 Documentation, CI and publication handoff

**Completed and locally verified.** Current README, architecture/sequence diagrams, API/adapter/reliability guides, runbook, testing/maintenance guide and CI are present. Clean build passed 86 backend tests; final browser run passed 13. A fresh isolated source build verified core/monitoring startup, real 503/replay, preserved receipt/effects across down/up and intentional complete reset without changing existing development data. Static contract/workflow/docs checks passed. See [phase 10 report](../phase-10-report.md). GitHub CI results are recorded separately on the authorized PR.

**Depends on:** 1–9. **Size:** small to medium. Complete the professional project README, architecture/sequence diagrams, reliability limitations, API and adapter guide, example integrations, testing instructions, operational runbook, troubleshooting notes and measured benchmark report. Screenshots or a recording are optional presentation work after the functioning project is complete.

Provide a clean project structure, .gitignore, sample environment configuration with no credentials, pinned dependencies, and a CI workflow file that runs the established checks. The user has authorized committing/pushing this phase and opening a PR; its CI checks may run on GitHub. Do not merge or deploy. Make the unselected project license visible rather than inventing ownership or licensing claims.

**Exit evidence:** follow the README from a clean local directory/build state; reproduce core and observability startup, tests and demo; verify reset semantics and limits; confirm every advertised capability has evidence. Update project-state.md with completed chunks, exact commands/results, known limitations and any remaining optional work. Commit verified work on a codex/ phase branch, push it and open a PR against main. Record remote CI separately from local evidence; leave merging to the user.

## Suggested final project structure

The runtime modules and examples are implemented. Phase 10 supplies the architecture overview, operations/testing guides and CI. Historical reports remain under outputs/.

~~~text
relay/
  README.md
  AGENTS.md
  pom.xml and Maven wrapper
  relay-adapter-api/
  relay-app/
    intake, routing, dispatch, persistence, recovery, operations packages
    database migrations and versioned schemas
  demo-services/
  examples/adapter-example/
  dashboard/
  deploy/compose.yaml and observability configuration
  scripts/setup-local.sh, build.sh, smoke.sh and fault/workload helpers
  docs/architecture.md, testing.md, reliability/, api/, adapters/, operations/
  outputs/phase-9-performance.md and relay-plan/research.md
  .github/workflows/ci.yml
  .gitignore and environment example
~~~

## Dependency order and maintenance

The critical path is 1 → 2 → 3 → 4 → 5 → 6 → 8 → 9 → 10. Chunk 7 can overlap 6, and dashboard layout can progress against stable contracts. Keep state-machine ownership and migrations under one coordinated implementation path.

At every chunk boundary, update project-state.md with completed behavior, tests actually run, known failures, changed decisions, and the next small task. Keep research findings separate from measurements. Recheck supported dependency versions when implementation starts and before publication; a documentation label of stable is not proof of current support or cross-library compatibility.

## Optional work after the complete MVP

1. Kafka ingress with offset commit after durable acceptance and duplicate handling; then consider Kafka outbound plus an outbox if there is a concrete use case.
2. A Camel-backed adapter only when adding a genuinely different protocol demonstrates its value.
3. A real producer outbox example to explain the upstream database/Relay dual-write boundary.
4. Retention/archival and benchmark-driven scaling improvements.
5. OCI deployment or public authentication only as separately scoped follow-up work.

None of these is a condition for the first MVP's success.
