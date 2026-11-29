# Phase 5 — persistent retries and destination isolation

Implemented and verified November 28, 2026. Phase 5 was authorized; phases 6 onward remain unstarted. All work stayed local, with no Git operations or publication.

## Implemented scope

- Full-jitter exponential backoff with persisted next-attempt timestamps, bounded by reservation budget and cycle deadline. Retry scheduling, attempt completion and transition history commit together under the existing ownership guards.
- Delta-seconds and RFC1123 Retry-After handling. Server delays can extend a retry; requests that cannot fit within the deadline become preserved dead letters rather than retrying early. Success retains the previous scheduled timestamp for inspection.
- Retryable HTTP failures and ambiguous timeouts/connection failures recover automatically within bounds. Permanent errors terminate immediately. Unknown lease recovery also uses jitter without changing the original request or receiver key.
- Resilience4j circuit breakers per destination, with one half-open probe and permit release when dispatch cannot proceed. Circuit-open deferrals spend no attempt budget; deadline maintenance continues while breakers are open.
- Bounded per-destination virtual-thread execution. Capacity is acquired before claiming, with no unbounded queue of leased work. Healthy notifications proceed while inventory waits on a response.
- Shutdown stops executor submissions and drains active work, leaving unresolved ownership recoverable through leases.
- Runtime destination inspection, timeout/dispatch/deferral counters, durable dispatch/retry markers and next-attempt visibility. Dashboard copy now accurately describes available API capabilities; event UI/replay controls remain future work.

No new SQL migration was needed: phase4's V4 ledger already supplied the scheduling and budget fields. Receiver schemas remain V2. Budgets/deadlines are snapshotted at intake; existing due times are not reset by configuration changes or process restarts.

## Verification evidence

**58 Maven tests passed**, zero failures/errors/skips. The suite includes six deterministic retry-policy tests, thirteen PostgreSQL ledger tests and seven active-worker tests using PostgreSQL plus real local HTTP servers. Existing intake, schema, transport, adapter and extension tests also passed.

Checks cover full jitter and its cap, Retry-After seconds/date/invalid/past/large values, deadline/budget exhaustion, permanent errors, transactional retry rollback, no-budget circuit deferrals, 503 and timeout recovery, throttling excluded from breaker failure counts, actual breaker opening/recovery, a bounded half-open probe, healthy destination progress during slow inventory calls, local capacity bounds and graceful shutdown draining. Ownership race/crash tests remain passing.

The frontend build and four Playwright regression tests passed after the copy update. Docker built and started successfully against the existing persistent database. A packaging-only Maven pass refreshed the local JAR with the updated frontend; it does not replace the passing full test run.

`python3 scripts/verify-phase5-retries.py` stopped the real inventory container and submitted four events. Inventory's circuit opened while all notifications delivered. Restoring inventory caused automatic recovery: every event delivered within its stored budget, and every destination retained exactly one effect per key.

The process-crash regression passed with the new retry/concurrency implementation. A real JVM was killed after inventory committed but before Relay received its response. Restart retained UNKNOWN history, scheduled/recovered another attempt and acknowledged the original effect with the same key. A future notification timestamp survived restart without early reservation. The crash script's test scheduling was adjusted for concurrent destination workers; no production fault hooks were added.

OpenAPI 3.1 validated; the served document matched its source; the live destination response matched its schema. Final runtime inspection showed closed breakers and released capacity. The earlier phase4 due-time preservation assertion exposed a potential bookkeeping regression during review; terminal completion now preserves that timestamp, with a ledger regression assertion and process-restart verification.

## Reproduce and inspect

Use `./scripts/build.sh`, then the normal Compose startup from the [README](../README.md). Run `python3 scripts/verify-phase5-retries.py` for real receiver outage/recovery. Run `python3 scripts/verify-phase4-crash.py` for committed-effect ambiguity and JVM recovery. These scripts preserve synthetic records and restore the local stack.

Inspect `/api/v1/destinations`, event receipts, delivery detail and `/api/v1/deliveries/{id}/history`. See the [retry and isolation contract](../docs/reliability/retries.md) for configuration, status semantics and counter limits. The [ownership guide](../docs/reliability/ownership.md) describes the retained fencing protocol.

Evidence is retained in `work/logs/phase5-build.log`, `phase5-frontend.log`, `phase5-browser.log`, `phase5-compose-build.log`, `phase5-compose-up.log`, `phase5-runtime-retries.log`, `phase5-crash-regression.log`, `phase5-contract.log` and `phase5-final-contract.log`. Runtime snapshots are in `work/phase5-retry-evidence.json` and `work/phase4-crash-evidence.json`.

## Limits and next phase

Breaker state, capacity and diagnostic counters are local and reset on restart. Capacity bounds local tasks, not remote work that may continue after timeout. Persistent histories and receiver inboxes remain authoritative. There is no universal exactly-once guarantee, ordering guarantee, automatic retention or public-hosting security. Receiver deduplication only covers the same retained key and exact prepared bytes.

Defaults are 1s backoff base, 8s cap, five reservations, ten-minute cycles, two local tasks per destination and a five-second open-circuit interval. Leases remain ten seconds with two-second full-response deadlines. Configuration bounds and supported Retry-After forms are documented. History inspection is limited to the first100 attempts/transitions; pagination and guarded replay belong to phase6.

Phase6, when authorized, adds dead-letter filtering/investigation, replay request idempotency, guarded cycle transitions and retained history. No replay endpoint is implemented in phase5.
