# Relay demonstration and MVP acceptance

The finished MVP should make reliability visible in a repeatable three-to-five-minute local demonstration. These are planned acceptance criteria; no application or benchmark has been run yet.

## Demonstration story

The producer submits order.created. Inventory records reservations and notifications records order received. These are independent consumers. A notification is not evidence of inventory success, payment completion, or a completed order saga. Two receivers are enough to show partial failure; a payment service would add little to this story.

| Approximate time | Action | Visible evidence |
| --- | --- | --- |
| 0:00–0:30 | Submit one healthy order. | One accepted event, two completed deliveries, two schema-specific requests, one effect at each receiver. |
| 0:30–1:00 | Set inventory to 503 before commit; submit a fixed batch of roughly eight events. | Notifications complete while inventory attempts fail. |
| 1:00–2:00 | Inspect inventory while automatic policy runs. | Scheduled backoff, circuit opening, suppressed calls, bounded half-open probes, error history and eventual DLQ by attempt budget or 60 s demo deadline. |
| 2:00–3:00 | Restore inventory and replay selected failed deliveries. | Original delivery keys, new replay cycles, retained history, successful inventory effects, no resending successful notification siblings. |
| 3:00–4:00 | Set inventory to commit then delay/drop its response for the next delivery. | Relay observes an ambiguous timeout and retries; receiver request count exceeds its effect count, which remains one. |
| 4:00–5:00 | Open the timeline and telemetry. | Linked traces, queue recovery, retry/circuit metrics, and a concise explanation of the acknowledged outcome. |

The main walkthrough may end sooner; waits should be bounded by the labelled demo policy. The UI must show state transitions produced by the engine, not advance a scripted simulation. Warm dependencies and images before an interview. Initial downloads require network access; the prepared runtime should not need external services.

The commit-then-response-failure mode affects only the first response for a new delivery key. Later identical requests return the stored result promptly. Count received requests and committed effects separately. Turning a fault mode off must preserve the receiver inbox and effects; otherwise the demonstration would erase the evidence it is meant to show.

Provide a short alternative CLI script using the same API. A separate advanced demonstration stops and restarts Relay with committed pending work. This should preserve the queue and recover expired claims without creating duplicate receiver effects.

## Acceptance matrix

| Capability | Required evidence |
| --- | --- |
| Durable acceptance | 202 follows event and all initial delivery commits; a killed process recovers committed work; failed commits produce no acceptance. |
| Reusable integrations | Generic webhook, mapped inventory REST adapter, inbound order normalizer, and a separately compiled example extension with instructions. |
| Asynchronous execution | Intake returns without waiting for receivers; processing state and pending work persist across restart. |
| Validation/transformation | Invalid event data has understandable field errors; both target shapes validate; old replay requests retain their original prepared form. |
| Isolation and recovery | Inventory failure does not stop notification progress; retries, circuit suppression, deadline expiry, DLQ and replay work against real endpoints. |
| Idempotency | Concurrent repeated intake creates no new fan-out; receiver commit followed by response failure still produces exactly one demonstrated effect for that delivery key. |
| Worker correctness | Real database tests prove claim contention, expiry, guarded reservation/completion, and stale-worker handling. |
| Recovery API correctness | Concurrent replay and ambiguous replay responses preserve one operation/cycle; new replay of a successful delivery is refused. |
| Operations UI | Real data, filtering, retry ETA, attempt timeline, terminal reason, replay eligibility/results, and reliable loading/error states. |
| Observability | Correlated logs; persisted context and distributed attempt traces; provisioned metrics dashboard; queue-age and error indicators. |
| Developer experience | Reproducible build/start/test commands, useful OpenAPI/examples, adapter guide, architecture and limitations, failure walkthrough and runbook. |
| Performance | One reproducible bounded workload with measured results and acceptance accounting; no unsupported scale claims. |
| Local handoff | Repository-ready files and local CI configuration; no Git writes, remote modifications or publishing by the assistant. |

## High-value test cases

Use unit tests for classification/backoff/deadline math and deterministic transformations; real PostgreSQL tests for transaction and concurrency boundaries; fault integration tests for network and process behavior; and a few browser smoke tests for the operator workflow. Avoid broad shallow coverage targets.

The consequential cases are duplicate intake with equal/different content, duplicate intake after a route change, partial acceptance rollback, reservation after stale ownership, crash after receiver commit, failed status persistence, expired lease reclamation, removed destination recovery, Retry-After beyond deadline, blocked-circuit expiry, healthy-target progress during outage, concurrent replay, lost replay response followed by success, and durable receiver deduplication after restart.

Use deterministic fault hooks enabled only for tests/demo, injected clocks and randomness, and polling assertions with deadlines. Toxiproxy proves TCP latency/disconnection behavior; simulator modes prove HTTP status and business commit behavior. Neither replaces the other.

## Evidence and operational runbook

For each failure, the finished runbook should answer: what was accepted; which destination failed; whether the outcome is known or ambiguous; whether another attempt is scheduled; why it reached DLQ; what the operator must repair; which delivery can safely be replayed; and how to verify the receiver effect.

Demonstrate a successful reset only after stopping workers and draining or stopping fixtures, then clearing the demo records consistently. Document that removing volumes destroys the demonstration's durability and idempotency history. Core operation must tolerate unavailable telemetry. No public service or real payment/email integration is needed.

The project is done when this evidence exists, not when every technology on the original wishlist appears in its dependency list.
