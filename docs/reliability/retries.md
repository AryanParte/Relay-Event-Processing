# Retries and destination isolation

Retry scheduling builds on the ownership protocol. Completed attempts preserve their actual outcome while the delivery either completes, waits durably or becomes a dead letter. Decisions and next-attempt timestamps commit with the attempt and history; workers do not sleep to implement retry delays.

## Retry contract

ACKNOWLEDGED completes the delivery. HTTP 408, 429, 500, 502, 503 and 504 are retryable. Timeouts, connection failures and ambiguous transport exceptions produce UNKNOWN and are retryable within the same bounds. Other HTTP statuses, including redirects and unsupported acknowledgement statuses, are terminal. Built-in receivers acknowledge with HTTP 200. The runtime preserves the original bytes and receiver key on every attempt.

For reservation number n, sample full jitter from zero through min(cap, base × 2^(n−1)). The 250ms poll interval supplies an effective scheduling floor. Delta-seconds or RFC1123 HTTP-date Retry-After can increase the selected delay but never shorten it. Past dates and zero fall back to jitter; malformed values are ignored. Very large numeric delays saturate far beyond the supported cycle horizon and terminate rather than causing an early retry. If another attempt cannot fit before the cycle deadline, preserve a dead letter with RETRY_EXCEEDS_DEADLINE history.

PostgreSQL time controls the decision. The scheduled timestamp persists across restarts and is not overwritten on terminal completion. Crash recovery applies jitter to unfinished RESERVED attempts, records them UNKNOWN and retains their spent reservation budget. Claims lost before reservation can be requeued without spending budget. The cycle deadline bounds both cases.

| Setting | Default | Scope |
| --- | --- | --- |
| `relay.retry.base-ms` | 1000 | Backoff base; at least 1ms |
| `relay.retry.cap-ms` | 8000 | Backoff ceiling; at least base, at most one hour |
| `relay.retry.max-attempts` | 5 | 1–100 reservations; snapshotted into new deliveries |
| `relay.retry.cycle-ms` | 600000 | 3 seconds–24 hours; new delivery deadline |
| `relay.dispatch.concurrency-per-destination` | 2 | 1–8 active local tasks per destination |
| `relay.dispatch.breaker-open-ms` | 5000 | 100ms–60s open interval |
| `relay.dispatch.poll-ms` | 250 | Poll interval |

Environment equivalents use uppercase underscores, e.g. RELAY_RETRY_BASE_MS. Validation rejects invalid policy/capacity settings at startup. Existing deliveries retain their stored budgets/deadlines and due times; a future retry calculation uses the currently configured backoff bounds. The ten-second lease, two-second full-response deadline and 500ms connect timeout remain fixed in this MVP.

## Circuit and capacity behavior

Each configured destination has a Resilience4j breaker: a four-call count window, minimum four health observations, 50% failure threshold, five-second open interval by default and one half-open probe. Successful acknowledgements count as success. Unknown transport outcomes, HTTP408 and server error statuses count as failures. Throttling, validation failures and redirects release the permit without contributing a health observation; a throttled half-open probe therefore does not close the circuit.

Capacity is acquired before a database claim. Each destination can occupy only its own slots; there is no unbounded backlog of claimed work. Two destinations with two slots each bound the process to four active dispatch tasks. HTTP calls run on virtual threads, allowing notifications to proceed while inventory waits on a response. This limits local exchanges, not work that may continue remotely after a timeout.

An open circuit moves a claimed delivery to RETRY_WAIT for one second and records CIRCUIT_OPEN without creating an attempt or spending budget. Maintenance still evaluates all active cycle deadlines and missing configuration even when no breaker permit is available. Failed reservation/dispatch guards release breaker permission and capacity. An application shutdown stops new submissions to the executor, drains active tasks for up to eight seconds, then interrupts remaining work; unresolved ownership remains recoverable through leases. Database operations also retain their existing bounded timeouts.

Circuit state and capacity are local to one process; they reset at restart and are not coordinated across replicas. Persistent delivery history remains authoritative. This is not a production multi-instance isolation guarantee.

## Inspection and verification

`GET /api/v1/destinations` returns worker enablement, per-destination circuit state, active tasks, capacity, transport dispatches, timeout count, circuit deferrals and capacity deferrals. Counters reset on restart. Capacity deferrals count skipped polling slots, not individual delivery failures. Active tasks include claim/bookkeeping work, not just sockets.

`GET /api/v1/deliveries/{id}/history` now includes `next_attempt_at` in ownership metadata. Durable history distinguishes CLAIMED, RESERVED, DISPATCH_STARTED, RETRY_SCHEDULED, CIRCUIT_OPEN, completion and terminal reasons. DISPATCH_STARTED is a durable intent marker immediately before the call, not proof that a receiver saw bytes. Attempts remain the authoritative reservation count.

`./mvnw verify` covers deterministic jitter and Retry-After, persisted scheduling, no-budget deferrals, expired deadlines, retry-transaction rollback, transient/timeout recovery, permanent failures, actual breaker transitions, bounded half-open probes, destination isolation and graceful draining against PostgreSQL and real local HTTP servers. `python3 scripts/verify-phase5-retries.py` verifies outage/recovery using the real Compose receivers and retains synthetic records. The phase4 crash check remains available to verify ambiguous committed effects after process loss.

The [replay API](replay.md) and [operational dashboard](../../dashboard/README.md) support investigation and recovery. Public authentication and automatic retention remain outside the MVP.
