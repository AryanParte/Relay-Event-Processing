# Relay architecture and reliability contract

Current implementation: phases1–9 complete and verified. See [project state](project-state.md), [phase9 evidence](../phase-9-report.md), [ownership implementation](../../docs/reliability/ownership.md) and [retry/isolation implementation](../../docs/reliability/retries.md). Phase6 replay and investigation APIs are implemented and verified. Phase7 telemetry and operational controls are implemented and verified. Phase8 operational UI and basic receiver fault controls are implemented and verified. The architecture below describes the full target MVP; the linked implementation guides are authoritative about current behavior.

Relay is one modular Java application with PostgreSQL event/delivery intent, leases, attempts, schedules and history. Canonical/webhook intake prepares immutable destination requests. Bounded workers invoke reusable HTTP adapters; two independent receiver schemas persist inboxes and simulated effects. A React operational dashboard is served by Relay. Source and destination identities, frozen bytes and idempotency keys survive retry/recovery.

## Runtime and boundaries

The following diagram describes the target MVP. Intake, worker, receiver effects, ownership recovery, retries and replay APIs are implemented; telemetry and operational APIs are implemented; the operational UI and basic HEALTHY/503 receiver controls are implemented.

~~~mermaid
flowchart LR
  P[Order producer or webhook] --> A[Relay intake API]
  U[React operations dashboard] --> A
  A --> V[Validate and prepare routes]
  V --> D[(PostgreSQL delivery ledger)]
  D --> W[Bounded delivery workers]
  W --> R[HTTP adapters and circuit breakers]
  R --> I[Inventory simulator]
  R --> N[Notification simulator]
  I --> ID[(Inventory owned tables)]
  N --> ND[(Notification owned tables)]
  W --> D
  A --> O[Metrics logs and traces]
  W --> O
~~~

The default local runtime has four containers: Relay with its built SPA, PostgreSQL, inventory, and notifications. The two receiver containers reuse one simulator codebase but expose independent endpoints and own separate database schemas and credentials. They never read Relay tables. Sharing a PostgreSQL server reduces local infrastructure; it is a shared failure domain, not a distributed transaction. The producer is a script or the dashboard, rather than another permanent service.

The implemented optional observability profile adds Prometheus, Grafana, and a monolithic Tempo trace backend with local storage. Grafana reads Prometheus and Tempo. Select monolithic mode explicitly: Tempo's distributed mode introduces a Kafka-compatible queue, which is outside this design. A separate OpenTelemetry Collector and log indexing service are unnecessary initially. Toxiproxy belongs in integration tests or an optional advanced fault profile. [Tempo deployment modes](https://grafana.com/docs/tempo/latest/configuration/)

Within Relay, use packages for intake, routing/preparation, persistence, dispatch, recovery, and operations. Extract only a small adapter API module for reuse. No separate scheduler service, workflow service, discovery service, or API gateway is needed.

## Event and API contract

The canonical input is CloudEvents 1.0 structured JSON over HTTP, with JSON event data and local JSON Schema 2020-12 validation. This is a deliberately limited transport subset. CloudEvents defines the identity pair source and id; it does not itself deliver or validate business data. [CloudEvents specification](https://github.com/cloudevents/spec/blob/v1.0.2/cloudevents/spec.md)

| Endpoint | Status and contract |
| --- | --- |
| POST /api/v1/events | Implemented: validate, prepare, commit event and delivery records, then return 202 with a receipt and Location URL; an accepted duplicate returns 200. |
| GET /api/v1/events | Implemented: list receipts, default limit 20/offset 0, bounds 1–100/0–10000, newest accepted first, no total count. |
| GET /api/v1/events/{eventId} | Implemented: receipt and per-destination status. The URL ID is Relay's internal UUID. |
| GET /api/v1/deliveries/{deliveryId} | Implemented: current status, destination, versions, stable key, frozen request and last outcome. Attempts/transitions/replay receipts are paginated at /history. |
| POST /webhooks/orders | Implemented: normalize order JSON using stable X-Order-Event-Id. |
| GET /api/v1/deliveries?status=DEAD_LETTER | Implemented: exact status/destinationId/eventId filters, bounded live offset pages with hasMore. |
| POST /api/v1/deliveries/{id}/replays | Implemented: transactionally requeue a dead letter with a global request UUID and expected cycle; repeated commands resolve the original receipt. |
| GET /api/v1/destinations | Implemented: local circuit/capacity state and diagnostic counters. |
| GET /api/v1/overview | Implemented: one database snapshot of counts, state/destination totals and oldest active age;503 on storage failure. |
| /api/v1/demo/* | Planned: submit bounded sample batches and change fixture fault modes in local demo mode. |

The webhook normalizer calls the same intake service. Current canonical intake returns 400 for malformed JSON, 413 above 256 KiB (including unknown-length requests), 415 for unsupported media type/charset/encoding, 422 for invalid envelope/data, unknown schema/type, no route, or invalid target payload, and 409 for conflicting identity reuse. Storage errors return 503 with uncertain-acceptance guidance. Structured errors contain `code`, `message`, and `violations` with JSON Pointer paths. Invalid input is rejected before acceptance; it does not become a delivery dead letter.

After basic parsing and identity extraction, look up an existing source/id before applying current schema or route rules. Compare using PostgreSQL `jsonb` equality after removing only top-level `traceparent` and `tracestate`: object key order, whitespace and numerically equal representations are equivalent; array order, missing versus supplied attributes, and other content remain significant. No producer timestamp is generated. An equivalent repeat returns the original receipt without modifying its envelope, trace context or prepared requests. Different content conflicts. Parsing, UTF-8/Unicode, identity-byte and resource bounds still apply to duplicates. A future admission guard must preserve this duplicate-before-new-admission ordering.

For a new identity, validate, resolve versioned static routes, run pure deterministic transformations, validate target payloads, and freeze prepared requests before the transaction. No remote I/O occurs here. In one transaction, insert the immutable event and one delivery per destination. A database uniqueness constraint arbitrates concurrent first submissions using `INSERT ... ON CONFLICT DO NOTHING`. A losing request re-reads the stored event in a separate READ COMMITTED statement and applies the same duplicate/conflict rule. The separate statement can observe a concurrent winner after its commit. An initial lookup alone is never sufficient deduplication.

A 202 response means durable acceptance by Relay, not receiver success. A crash after commit but before the response makes acceptance ambiguous to the producer; resubmitting the same identity resolves that ambiguity. A database failure must never produce a false acceptance. HTTP 202 is explicitly noncommittal about eventual completion. [HTTP semantics](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.3)

## Persistence model

The table below is the complete target model. Phases1–7 implement events, delivery ownership/budgets/schedules, attempts, transition history, replay operations and receiver records. Trace context and attempt references are persisted in V6; latency is measured in process histograms rather than persisted per attempt.

| Record | Essential information |
| --- | --- |
| Event | Internal ID, producer source/id, immutable normalized envelope, accepted time, schema version, trace context. |
| Delivery | Event/destination identity, frozen method/relative path/body/content type and identity-affecting headers, adapter/route/transform versions, stable idempotency key, status, due time, claim token, lease expiry, current cycle, cycle deadline and dispatch budget. Secrets remain runtime configuration. |
| Delivery attempt | Delivery and cycle, claim/attempt ID, reserved/start/end times, status or unknown outcome, error class, bounded response metadata, duration and trace reference. |
| Delivery history | State changes, circuit/bulkhead deferrals, expiry, replay operation ID and reason; enough to reconstruct recovery without deleting previous attempts. |
| Replay operation | Global request UUID, delivery, expected/resulting cycle, acceptance timestamp, fresh deadline and attempt budget; immutable acceptance receipt. |
| Receiver inbox and effect | Unique idempotency key, request fingerprint, stable result, and the corresponding inventory reservation or received-notification record in one receiver transaction. |

Delivery is unique per event and destination. Due-work indexes cover active status, destination, and next-attempt time; an expiry index supports lease recovery. Use explicit JDBC and Flyway migrations so locking and conditional updates stay visible. Use database time for due dates and leases. Maintain a stable lock order and short transactions.

The DLQ is a durable delivery state and filtered view, not another broker or duplicated queue table. The event's aggregate UI state is derived from its deliveries. One successful target must not hide another target's failure.

## Worker and state transitions

Implemented through retries, terminal states and guarded replay transitions.

~~~mermaid
stateDiagram-v2
  [*] --> PENDING
  PENDING --> IN_FLIGHT: due and claimed
  RETRY_WAIT --> IN_FLIGHT: due and claimed
  IN_FLIGHT --> DELIVERED: acknowledged
  IN_FLIGHT --> RETRY_WAIT: transient or unknown outcome
  IN_FLIGHT --> RETRY_WAIT: circuit or capacity deferral
  IN_FLIGHT --> DEAD_LETTER: permanent error or exhausted policy
  PENDING --> DEAD_LETTER: cycle deadline expired
  RETRY_WAIT --> DEAD_LETTER: cycle deadline expired
  DEAD_LETTER --> PENDING: guarded manual replay
~~~

1. Select due work fairly across configured destinations, only up to available global and per-destination capacity. Claim rows in a short transaction using FOR UPDATE SKIP LOCKED; assign a unique claim token and lease expiry.
2. Commit before network I/O. Check breaker permission and remaining cycle budget. Deferrals reschedule without creating a dispatch attempt. Release any capacity or breaker permit when no call can run.
3. Reserve an attempt and consume its cycle budget atomically, conditional on the current claim token, cycle, IN_FLIGHT state, unexpired lease/deadline, and available budget. If this guard fails, release permits without dispatch. Execute one HTTP call with connection and total request deadlines. Disable hidden client and adapter retries.
4. In a short transaction, persist the outcome and transition the delivery only if its claim token still matches. An old worker must not overwrite a newer claim, cycle, or terminal result.
5. Reclaim expired leases and invalidate ownership on every transition out of IN_FLIGHT. Unfinished reserved attempts become outcome unknown and count against the bounded dispatch budget. A crash may have occurred before sending or after the receiver committed; durable reservation counts are not exact network-call counts. Recovery and deadline scans cover all active deliveries, including destinations/adapters removed from current configuration, so those records terminate clearly instead of becoming stranded.

PostgreSQL documents SKIP LOCKED as suitable for queue consumers, but the lease and recovery protocol remains application work. [PostgreSQL SELECT](https://www.postgresql.org/docs/18/sql-select.html)

A stale token protects Relay's database state; it cannot stop an already issued HTTP request. Lease expiry can therefore cause overlapping remote requests. Receiver idempotency is still required. The lease must exceed the total request deadline plus a margin for bookkeeping. Never hold database row locks during an HTTP call, and never claim a large batch that waits in an unbounded executor queue.

## Retries and isolation

Persist the next-attempt timestamp using capped exponential backoff with full jitter: sample uniformly between zero and min(cap, base multiplied by 2 to the power of retry index). The poll interval imposes a scheduling floor. Honor a valid Retry-After value by waiting at least that long; if it extends beyond the cycle deadline, dead-letter the delivery instead of retrying early. Inject time and randomness in policy tests. Retries amplify load and timeouts can follow successful remote side effects. [AWS retry guidance](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/)

| Outcome | Initial policy |
| --- | --- |
| Configured successful 2xx acknowledgement | Mark delivered. Fixtures respond only after their transaction commits. An arbitrary receiver's 202 means accepted there, not business completion. |
| Connection failure, request timeout, 408, 429, 500, 502, 503, 504 | Retry within budget/deadline; preserve any outcome ambiguity. |
| Other 4xx, redirect, unsupported success contract, unexpected status | Terminal by default with a clear category; adapters may explicitly classify a documented case. Do not follow redirects automatically. |
| Circuit open or per-target capacity unavailable | Defer without spending dispatch budget; never report this as a remote failure. |
| Lease expires with an unfinished attempt | Unknown outcome; retry or dead-letter according to remaining budget/deadline. |

Use a Resilience4j breaker per configured destination and bounded per-destination concurrency. A circuit breaker is not a concurrency limiter. Record connection failures, timeouts, and selected server failures in breaker health; keep validation errors and throttling distinct. Relay owns the only persistent retry loop. [Resilience4j circuit breaker](https://resilience4j.readme.io/docs/circuitbreaker)

Current default settings: 250 ms poll, two concurrent calls per target, 500 ms connect and 2 s total request timeout, 10 s lease, 1 s backoff base, 8 s cap, five dispatch reservations per cycle, ten-minute maximum cycle age. Open the breaker after at least four observed calls with a 50% failure threshold; wait 5 s before a single half-open probe. These are demo values to tune under tests, not production recommendations. A general local profile can use a longer delivery deadline.

Expiry must be checked even when no breaker permit is available. Otherwise an open circuit can postpone work forever. Breaker state is in memory, resets on restart, and is not coordinated across replicas; the MVP is explicitly single-instance. Concurrent-claim tests validate database ownership without claiming multi-instance production readiness.

## Idempotency and replay

The implemented phase6 API, concurrency ordering, pagination and configuration behavior are specified in [the replay contract](../../docs/reliability/replay.md). V5 adds the receipt table and replay-linked audit entries. Historical requests are never re-prepared.

There are two boundaries: producer identity prevents repeated intake from creating extra fan-out, while a stable per-delivery key prevents participating receivers from repeating effects. Each receiver records its key and applies its effect in the same transaction, protected by a uniqueness constraint. It returns the stored result for an identical repeat and rejects a mismatched payload. A standalone Idempotency-Key header does nothing unless the receiver honors it. [AWS idempotent API guidance](https://aws.amazon.com/builders-library/making-retries-safe-with-idempotent-APIs/)

Replay preserves the original event, destination identity, prepared request, and idempotency key. It appends an audit entry and starts a fresh bounded cycle with a new deadline. Persist the operator request ID and replay result in the same transaction as the guarded state/cycle transition. Resolve an existing request ID before checking new-replay eligibility: a repeated API request returns its original operation result even if that replay has since delivered successfully. Reusing an operator ID for different parameters conflicts. A new replay operation on an already delivered or active delivery is rejected. The initial UI replays one delivery at a time; a bounded selection can call this same endpoint and show individual results.

Never silently re-transform an old event during replay. An edited payload is a new event with explicit lineage and potential new business effects, outside the initial replay UI. Configuration changes must preserve the logical receiver and historical prepared-request contract. Removing an adapter or required destination configuration must surface a clear terminal configuration error.

Retain event identities, delivery history, and receiver deduplication records for the same replay lifetime. For the small MVP, keep them until an explicit demo reset, disclose growth, and provide a deliberate local reset command after stopping workers and draining receiver requests. Reset invalidates the old replay history; no automatic retention purge initially.

## Adapters and transformation

Phase 2 supplies the pure `RequestPreparer` contract described above. Phase 3 added a single-attempt delivery contract returning a typed acknowledgement, retryable failure with optional retry-after, or terminal failure. Keep preparation and delivery concerns separate; do not add network I/O to `prepare`. The runtime supplies deadlines and HTTP transport and owns delivery identity; phase7 supplies persisted context restoration and trace propagation. Adapters must not mutate queue state, schedule retries, or replace idempotency keys.

Ship a generic JSON webhook adapter and an inventory REST adapter mapping order item fields into the inventory contract. An inbound order webhook normalizer illustrates the opposite boundary. Register adapters explicitly in application configuration; do not build dynamic plugin loading or an expression language. Provide a small independent example module and a reusable contract-test checklist. Extract another abstraction only when a real second implementation needs it.

Schemas and transformations are versioned local resources and Java functions. Reject unknown versions and disable arbitrary remote schema resolution. This is payload validation and conversion; API evolution governance remains the separate Nexus project's concern.

## Operations and limits

Phase7's implemented [observability contract](../../docs/observability/README.md) defines explicit attempt/receiver spans, replay links, structured committed-operation logs, bounded metric labels, durable overview snapshots, unavailable gauge behavior and the approximate intake high-water guard. Telemetry export is bounded/best effort and does not control delivery; a real backend outage was verified. The optional Grafana dashboard covers operational metrics and Explore trace lookup. Phase8 supplies the product dashboard described below.

Phase8 adds overview counts, destination circuits/capacity, filtered events/deliveries, per-delivery attempts/transitions/replay receipts, dead-letter replay and local controls. The SPA polls reads after two seconds, aborts obsolete requests on navigation, labels stale snapshots and disables new replay eligibility after read failures. Server-authoritative cycle guards remain mandatory. Sample intake and replay commands persist their retry identity in browser storage before submission; uncertain retries use that identity after reload. This is single-operator browser convenience with localStorage limitations, not an additional durable queue. Event search is a literal substring scan with bounded response pages, intended for small retained datasets.

Local controls are explicitly enabled in Compose and default disabled elsewhere. Relay proxies only fixed configured receiver identities with the existing bounded HTTP transport. Receivers return503 before their transaction in UNAVAILABLE mode; HEALTHY restores request handling. Mode/request counts are process-local; effects/inboxes persist. No mode rewrites delivery state or erases receiver data. The local UI shows mode separately from readiness and circuit state. Phase9 adds a fixed3s pre-commit timeout and a commit-then-response-delay mode. The latter delays only the transaction-winning insert after commit; duplicates return the persisted result promptly, even across restart. Fault/benchmark checks passed phase9 verification; see [fault contract](../../docs/reliability/fault-verification.md).

Use JSON logs with event/delivery/attempt IDs and bounded error categories. Persist trace context at intake and create a span per attempt, propagating to receivers. Link manual replay to the original context rather than leaving spans open across backoff. The database boundary requires explicit context restoration. [Spring tracing](https://docs.spring.io/spring-boot/reference/actuator/tracing.html), [OpenTelemetry messaging conventions](https://opentelemetry.io/docs/specs/semconv/messaging/messaging-spans/)

Measure acceptance/rejection, dispatch and outcomes, deferrals, pending/DLQ counts, oldest pending age, queue wait, request latency, and acceptance-to-delivery time. Use bounded destination/status/error labels, never IDs or arbitrary URLs. [Prometheus guidance](https://prometheus.io/docs/practices/naming/)

Keep PostgreSQL durability enabled and use persistent volumes. Bound payloads, HTTP responses, worker concurrency, DB connection pools, and pending admission; apply a configured high-water mark with 503 responses before accepting more work. Poll and drain in batches. The high-water check is an approximate load guard, not a globally precise capacity guarantee. Preserve accepted work when telemetry fails. [PostgreSQL asynchronous commit caveat](https://www.postgresql.org/docs/18/wal-async-commit.html)

The target reliability claim is durable, retryable delivery attempts with at-least-once behavior, bounded automatic retries, and preserved dead letters. Phases1–7 implement durable intake, bounded delivery attempts, retry/recovery and manual replay; eventual success still depends on receiver recovery and valid historical configuration. There is no universal exactly-once guarantee, guaranteed eventual success, global/event ordering, cross-service atomicity, or survival of database volume loss. A fresh producer ID can encode duplicate business intent. A producer's own database-to-Relay dual write remains its responsibility. The fixtures avoid that separate problem.

Expose the app and operator tools on loopback; keep configured destinations allowlisted and fault controls demo-only. Full authentication, multi-tenancy, and public hosting are deferred. A future public deployment would need a separate operational and security design.


Phase9 measured the default single-instance worker at5 offered events/s for1,000 events. All2,000 deliveries and1,000 effects per receiver were reconciled. No runtime concurrency, retry or indexing change was justified by the sampled pool/queue behavior and indexed lookup plans at that load. See [performance conditions and limits](../phase-9-performance.md). The test-only Toxiproxy container does not change the normal four-service or optional seven-service runtime.
