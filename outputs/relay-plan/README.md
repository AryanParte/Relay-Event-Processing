# Relay implementation and research pack

**Current status: phases1–9 complete and verified.** Phase10 requires a new user request. Relay is independent of Nexus. The user authorized a commit and pull request after every completed phase in [AryanParte/Relay-Event-Processing](https://github.com/AryanParte/Relay-Event-Processing), superseding the earlier Git restriction. Interview rehearsal remains deprioritized.

Relay now accepts canonical events and order webhooks, validates and prepares destination requests, atomically persists delivery intent, dispatches with token/lease ownership, recovers process loss, and retries transient failures using durable jittered schedules. Independent receiver inbox/effect transactions deduplicate stable request keys. Per-destination circuit breakers and capacity limits protect healthy services. The dashboard exposes live overview, event search, delivery/history investigation, dead-letter replay and local HEALTHY/503 controls. Paginated dead-letter investigation and transactional idempotent replay preserve original requests and receiver keys.

Latest validation: 86 backend tests and 13 browser tests passed. Live pre/post-commit timeouts, receiver restart deduplication, four503 dead letters/replays and SIGKILL with pending/in-flight work passed. The 1,000-event workload delivered all2,000 destinations with1,000 effects per receiver; p95 acceptance44ms and event completion293ms at5 offered events/s. See [phase9 report](../phase-9-report.md) and [performance report](../phase-9-performance.md).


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

Remaining MVP work: phase10 final documentation, CI configuration and handoff. Do not treat planned features as implemented. There is no universal exactly-once or ordering guarantee; receiver deduplication requires retained inbox/effect records, and database-volume loss loses the ledger. Breaker state and capacity are process-local.
