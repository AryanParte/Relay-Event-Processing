# Phase 4 — durable ownership and crash recovery

Completed and verified November 28, 2026. The user authorized phase 4. No Git operations or publication occurred; phases 5 onward remain unstarted.

## Implemented

Relay V4 adds ownership tokens, leases, cycle deadlines, reservation budgets, durable attempt records and transition history. Claim, reservation, completion and recovery are separate short transactions. The worker claims one immediately executable delivery per destination visit and never holds database locks during HTTP I/O.

Reservation requires the current token/cycle, IN_FLIGHT state, remaining budget and enough lease/cycle time for the HTTP deadline. It consumes one attempt atomically with its history entry. Completion requires the same owner, a reserved attempt and unexpired ownership; stale workers cannot overwrite newer claims or terminal outcomes. Recovery marks unfinished reservations UNKNOWN, clears ownership, and either requeues with the original request/key or records a bounded terminal outcome. Missing destinations/adapters are included in maintenance.

Defaults are ten-second leases, two-second HTTP deadlines, five reservations and ten-minute cycles. Recovery preserves future due times. HTTP error retries, exponential backoff, Retry-After, circuit breakers and manual replay remain later phases. Phase 4 automatically requeues expired ownership; observed HTTP failures retain the earlier terminal policy.

`GET /api/v1/deliveries/{id}/history` exposes ownership, attempts and transitions. The [ownership guide](../docs/reliability/ownership.md) documents semantics, limits and reproduction. OpenAPI includes the endpoint and RETRY_WAIT compatibility.

## Verification

- Clean Maven reactor verification: **41 tests passed**, no failures/errors/skips. Nine new PostgreSQL ownership tests cover competing claims; concurrent reservation deduplication; recovery before reservation; unknown reserved attempts; stale token/cycle/deadline guards; bounded budgets; removed configuration; preserved future schedules; and reservation/completion rollback when audit writes fail.
- Existing intake, webhook, adapter, schema and transport tests passed, including the separate extension module. UI code did not change in this phase; its four passing regression tests remain phase 3 evidence, not a newly executed check.
- Docker build and startup passed against the existing persistent database, applying V4. All four services are healthy.
- **Real process crash:** the test proxy forwarded Relay's original request to inventory, waited for the actual committed HTTP 200 result, withheld the response, and signaled the test to SIGKILL Relay's JVM. SQL confirmed an IN_FLIGHT delivery and RESERVED attempt remained.
- After Compose restarted Relay, lease recovery preserved the first attempt as UNKNOWN and a second attempt completed as ACKNOWLEDGED. The stable receiver key returned the same effect ID; PostgreSQL contained exactly one inventory effect. History records CLAIMED, RESERVED, LEASE_EXPIRED and the new successful attempt/completion.
- The sibling notification was assigned a future due time before restart. Its due timestamp remained unchanged and no reservation occurred before it. Both deliveries eventually completed.
- OpenAPI 3.1 validation passed; final packaged contract and actual history response were checked against the source/schema.

The repeatable crash check is [scripts/verify-phase4-crash.py](../scripts/verify-phase4-crash.py). It uses JDK 21, Python 3, the built JAR and running Compose; it temporarily stops only Relay, runs a local JVM on port 18080, and restores Compose in finally. It preserves synthetic records. Logs live in `work/logs/phase4-build.log`, `phase4-compose-build.log`, `phase4-compose-up.log`, `phase4-crash.log`, `phase4-crashed-jvm.log` and `phase4-contract.log`. The successful crash receipt/history/effect evidence is `work/phase4-crash-evidence.json`.

## Architecture checkpoint and limits

The custom worker remains small enough to inspect: four ledger transaction methods, explicit SQL guards, bounded claims and recovery batches, and one runtime dispatch path. The passing race, rollback and real process-loss checks justify retaining this design for the MVP rather than introducing another scheduler dependency now.

A token cannot stop an HTTP request already in progress. Receiver idempotency is essential when a lease expires after remote commit. A reservation count is not an exact network-call count; UNKNOWN can mean either no remote effect or a committed effect. Database downtime delays maintenance, and PostgreSQL volume loss still loses the ledger. A claim lost before reservation consumes no attempt budget but remains bounded by cycle age.

This is a single-instance runtime with competing-consumer database tests, not a multi-instance production-readiness claim. Calls currently run sequentially with bounded deadlines; stronger destination concurrency isolation belongs to phase 5. History reads return at most 100 attempts and 100 transitions; pagination and guarded replay belong to phase 6. V4 records legacy unowned IN_FLIGHT work as uncertain and requeues it without inventing historical attempts; pre-V4 terminal records are untouched.

Next phase, when authorized: centralized retry policy, persisted jittered schedules, Retry-After, circuit breakers, concurrency isolation and graceful draining. Keep the ownership guards and transaction tests as invariants while adding those features.
