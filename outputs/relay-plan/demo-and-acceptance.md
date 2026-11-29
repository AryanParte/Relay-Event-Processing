# Relay demonstration and MVP acceptance

Phases1–8 established the intake, delivery, recovery, replay and observability evidence. Phase9 verified explicit timeout modes, TCP faults, process restart and the 1,000-event baseline. See [phase9 evidence](../phase-9-report.md) and [measurements](../phase-9-performance.md). This document tracks functional acceptance; an interview walkthrough or rehearsal is not required.

## Functional scenarios

1. A healthy order creates independently inspectable inventory and notification deliveries and one receiver effect per stable delivery key.
2. Inventory returns503 while notifications continue. Retry budgets, jitter, circuit deferrals, dead letters and guarded replay preserve accepted work and successful siblings.
3. Inventory times out before committing. Relay records an ambiguous UNKNOWN attempt and retries after recovery; the fixture records no effect for its rejected request.
4. Inventory commits but delays its first response beyond Relay's deadline. An identical retry returns the existing result promptly. The demonstrated effect remains singular even across receiver restart.
5. Relay is killed with pending/in-flight accepted work after a receiver commit. Restart reclaims leases, retains UNKNOWN history and preserves receiver deduplication.
6. A bounded workload records accepted events, every delivery state, independent receiver effects, latency, offered rate, queue behavior and query plans. Results are measurements, not capacity guarantees.

The receivers are independent consumers; a notification is not evidence of inventory success, payment completion or a completed order saga. All faults use actual HTTP/TCP behavior. No scenario advances a scripted delivery status or clears deduplication data to simulate success.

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
| Developer experience | Reproducible build/start/test commands, useful OpenAPI/examples, adapter guide, architecture and limitations, repeatable fault checks and runbook. |
| Performance | One reproducible bounded workload with measured results and acceptance accounting; no unsupported scale claims. |
| Local handoff | Source, documentation and verification evidence committed on phase branches with a PR, as now authorized by the user. Final CI/documentation handoff remains phase10. |

## High-value test cases

Use unit tests for classification/backoff/deadline math and deterministic transformations; real PostgreSQL tests for transaction and concurrency boundaries; fault integration tests for network and process behavior; and a few browser smoke tests for the operator workflow. Avoid broad shallow coverage targets.

The consequential cases are duplicate intake with equal/different content, duplicate intake after a route change, partial acceptance rollback, reservation after stale ownership, crash after receiver commit, failed status persistence, expired lease reclamation, removed destination recovery, Retry-After beyond deadline, blocked-circuit expiry, healthy-target progress during outage, concurrent replay, lost replay response followed by success, and durable receiver deduplication after restart.

Use deterministic fault hooks enabled only for tests/demo, injected clocks and randomness, and polling assertions with deadlines. Toxiproxy proves TCP latency/disconnection behavior; simulator modes prove HTTP status and business commit behavior. Neither replaces the other.

## Evidence and operational runbook

For each failure, the finished runbook should answer: what was accepted; which destination failed; whether the outcome is known or ambiguous; whether another attempt is scheduled; why it reached DLQ; what the operator must repair; which delivery can safely be replayed; and how to verify the receiver effect.

Demonstrate a successful reset only after stopping workers and draining or stopping fixtures, then clearing the demo records consistently. Document that removing volumes destroys the demonstration's durability and idempotency history. Core operation must tolerate unavailable telemetry. No public service or real payment/email integration is needed.

The project is done when this evidence exists, not when every technology on the original wishlist appears in its dependency list.
