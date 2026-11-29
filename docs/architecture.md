# Architecture

Relay is one modular Java application with a PostgreSQL delivery ledger and a React dashboard. Two independent receiver processes simulate inventory reservations and notifications. They share a database server for local convenience, but use separate roles/schemas and separate transactions. There is no cross-service transaction.

```mermaid
flowchart LR
  P[Producer or order webhook] --> API[Relay intake API]
  UI[React operations dashboard] --> API
  API --> V[Validate and prepare requests]
  V --> DB[(PostgreSQL delivery ledger)]
  DB --> W[Leased bounded worker]
  W --> A[Adapters and circuit breakers]
  A --> I[Inventory receiver]
  A --> N[Notifications receiver]
  I --> ID[(Inventory inbox and effects)]
  N --> ND[(Notification inbox and effects)]
  W --> DB
  API -. telemetry .-> O[Optional Prometheus / Grafana / Tempo]
  W -. telemetry .-> O
```

## Acceptance and delivery

```mermaid
sequenceDiagram
  participant P as Producer
  participant R as Relay API
  participant D as Relay database
  participant W as Worker
  participant X as Receiver
  participant B as Receiver database
  P->>R: Event with stable source and id
  R->>D: Look up accepted identity
  R->>R: Validate and freeze all destination requests
  R->>D: Transaction: event + all delivery intents
  D-->>R: Commit
  R-->>P: 202 receipt (durable intent)
  W->>D: Claim with token and lease; commit
  W->>D: Guarded attempt reservation; commit
  W->>X: Frozen request + stable idempotency key
  X->>B: Transaction: unique inbox + effect + result
  B-->>X: Commit
  X-->>W: Acknowledgement
  W->>D: Token-fenced completion; commit
```

Each destination progresses independently. A duplicate producer request returns the original receipt; a uniqueness constraint resolves concurrent first submissions. The runtime retains prepared bytes and preparation/route/adapter versions. A changed route cannot silently transform an old replay. No database lock spans HTTP I/O.

## A committed effect with a lost acknowledgement

```mermaid
sequenceDiagram
  participant W as Worker
  participant D as Relay database
  participant X as Receiver
  participant B as Receiver database
  W->>X: Request with key K
  X->>B: Atomically commit inbox K and effect
  Note over X,W: Response delayed beyond the client deadline
  W->>D: UNKNOWN outcome + persisted retry time
  Note over W,D: A worker crash instead leaves a reserved attempt; lease recovery marks it UNKNOWN
  W->>X: Retry same request and key K
  X->>B: Find matching committed result
  B-->>X: Existing result; no new effect
  X-->>W: Acknowledgement
  W->>D: DELIVERED under current claim token
```

A stale token prevents stale database completion, not a remote effect. Receiver idempotency remains necessary when requests overlap or time out. Reserving before dispatch makes crashes inspectable but means attempt counts are reservations, not exact network-call counts.

Retryable outcomes use persisted full-jitter schedules and bounded budgets/deadlines. Circuit-open deferrals consume no dispatch budget. Permanent/exhausted work becomes `DEAD_LETTER`. A replay requires the expected cycle and a globally unique command ID; it atomically appends a receipt/audit entry and starts a fresh bounded cycle while keeping the request and receiver key. Repeating the command returns the original receipt even after delivery succeeds.

## Implementation map

| Responsibility | Code / contract |
| --- | --- |
| Intake and atomic fan-out | `relay-app` intake, routing, persistence packages; [API](api/README.md) |
| Pure preparation and one-attempt transport | `relay-adapter-api`; [adapter guide](adapters/README.md) |
| Claim/reserve/complete/recover | `DeliveryLedger`, `DeliveryWorker`; [ownership](reliability/ownership.md) |
| Backoff, budgets, deadlines and isolation | [Retry contract](reliability/retries.md) |
| Investigation and replay | [Replay contract](reliability/replay.md) |
| Independent receiver transactions | `demo-services` receiver store/controller; [fault modes](reliability/fault-verification.md) |
| UI and operational diagnosis | [Dashboard](../dashboard/README.md), [observability](observability/README.md), [runbook](operations/README.md) |

## Decisions and tradeoffs

| Decision | Why / consequence |
| --- | --- |
| PostgreSQL queue with explicit JDBC and Flyway | Atomic event/fan-out acceptance and visible locking; Relay owns the tested lease/recovery protocol. Database polling and retained history limit scaling. |
| No Kafka in the MVP | HTTP ingress plus durable asynchronous dispatch meets the demonstrated use case. A second durable system would add coordination without a required broker integration. |
| Small adapter API, no Camel runtime | Two HTTP output contracts need little framework machinery. Different protocols may justify Camel later. |
| Resilience4j breaker, Relay-owned retry schedule | Reuses circuit mechanics while making retries survive process restart. Breaker state itself is process-local. |
| JSON Schema and versioned Java transformations | Bounded, local validation with inspectable mappings. No remote schema resolution or transformation language. |
| Polling React UI, optional telemetry services | Simple operational reads; telemetry outages do not govern acceptance or delivery. |

The [research record](../outputs/relay-plan/research.md) contains primary-source comparisons. The [full reliability contract](../outputs/relay-plan/architecture.md) covers state transitions, policy defaults and data ownership. The [measured baseline](../outputs/phase-9-performance.md) justified no scheduling or index tuning at its stated load.

This local single-instance design provides durable, retryable attempts and inspectable failures. It does not provide universal exactly-once processing, guaranteed eventual delivery, event ordering, cross-service atomicity, multi-tenant isolation or survival of database-volume loss. Receiver deduplication requires retained records; producer-side dual writes and repeated business intent under new identities remain outside Relay's guarantees.
