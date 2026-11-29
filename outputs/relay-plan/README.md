# Relay implementation and research pack

**Current status: phases1–8 complete and verified.** Phases9–10 require a new user request. Relay is independent of Nexus. The user has explicitly authorized committing and pushing the phase8 snapshot to [AryanParte/Relay-Event-Processing](https://github.com/AryanParte/Relay-Event-Processing); this overrides the prior local-only Git restriction for this publication. Interview rehearsal remains deprioritized.

Relay now accepts canonical events and order webhooks, validates and prepares destination requests, atomically persists delivery intent, dispatches with token/lease ownership, recovers process loss, and retries transient failures using durable jittered schedules. Independent receiver inbox/effect transactions deduplicate stable request keys. Per-destination circuit breakers and capacity limits protect healthy services. The dashboard exposes live overview, event search, delivery/history investigation, dead-letter replay and local HEALTHY/503 controls. Paginated dead-letter investigation and transactional idempotent replay preserve original requests and receiver keys.

Latest validation: 81 backend tests and 11 browser tests passed; the final affected API suite passed3 checks. Real browser-driven503 exhaustion/recovery preserved request/key/versions, successful sibling history and one receiver effect per destination. Production desktop/mobile views and actual response schemas passed. See [phase8 report](../phase-8-report.md) for evidence and limits; [phase7 report](../phase-7-report.md) retains telemetry outage/restart evidence.


| Document | Purpose |
| --- | --- |
| [Project state](project-state.md) | Current implementation, constraints, evidence and next boundary |
| [Architecture](architecture.md) | Target architecture and reliability contracts |
| [Roadmap](implementation-roadmap.md) | Ten bounded phases and exit criteria |
| [Research](research.md) | Primary-source platform research and technology decisions |
| [Functional acceptance](demo-and-acceptance.md) | Proposed final MVP failure cases; interview rehearsal is optional/deprioritized |
| [API guide](../../docs/api/README.md) | Intake, inspection and error contracts |
| [OpenAPI](../../docs/api/openapi.yaml) | Machine-readable API contract |
| [Adapters/receivers](../../docs/adapters/README.md) | Extension and receiver idempotency contracts |
| [Ownership](../../docs/reliability/ownership.md) | Leases, fencing and crash recovery |
| [Observability](../../docs/observability/README.md) | Traces, logs, metrics, overview, admission and optional monitoring |
| [Replay/investigation](../../docs/reliability/replay.md) | Replay identity, transactions, pagination and limitations |
| [Retry/isolation](../../docs/reliability/retries.md) | Retry settings, circuits, capacity and diagnostics |

The local stack remains Java21/Spring Boot/PostgreSQL plus two HTTP receivers and a React operational dashboard served by Relay. Durable intent and scheduling use PostgreSQL; no broker, Camel runtime, cloud dependency or Nexus integration is required. The existing libraries supply schema, HTTP, circuit and telemetry primitives.

Phase7 adds correlated JSON logs, persisted trace context, attempt/receiver spans and replay links, bounded-label metrics, a durable overview, an approximate admission guard, and an optional local Prometheus/Grafana/Tempo overlay. Core runtime stays independent of the monitoring services.

Remaining MVP work: expanded fault modes, measured fault/performance evidence and final handoff. Do not treat planned features as implemented. There is no universal exactly-once or ordering guarantee; receiver deduplication requires retained inbox/effect records, and database-volume loss loses the ledger. Breaker state and capacity are process-local.
