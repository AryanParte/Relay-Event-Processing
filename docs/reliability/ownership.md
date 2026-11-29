# Worker ownership and crash recovery

Phase 4 uses a short PostgreSQL transaction for each claim, reservation, completion and recovery batch. The worker visits each configured destination once per tick and claims only work it can send immediately: one synchronous call at a time, no executor backlog. A slow call can delay the other destination by its bounded HTTP deadline; stronger concurrency isolation belongs to phase 5.

1. **Claim:** select due PENDING/RETRY_WAIT work using `FOR UPDATE SKIP LOCKED`, issue a fresh UUID token, set a ten-second lease and append CLAIMED history in the same transaction.
2. **Reserve:** lock the delivery, then require matching token/cycle, IN_FLIGHT status, remaining attempt budget and at least two seconds left in both lease and cycle. Increment the reserved-attempt count and insert RESERVED attempt/history atomically. The token also identifies this attempt. A repeated reservation cannot consume another slot or authorize a second send.
3. **Send:** commit reservation before network I/O. The runtime uses the frozen body/headers and original receiver key, with a two-second full-response deadline. No database locks span this call.
4. **Complete:** require matching token/cycle, a reserved attempt, and unexpired lease/cycle. Update the attempt, delivery and history atomically and clear ownership. A stale worker cannot overwrite a newer claim or terminal state.
5. **Recover:** lock up to 100 eligible active records with SKIP LOCKED. An unfinished reserved attempt becomes UNKNOWN. Clear the token and lease. Requeue expired claims when budgets permit, or preserve a dead letter for expired cycle, exhausted reservations or missing configuration. Maintenance scans all active deliveries, including removed destinations/adapters and future-due work requiring termination.

PostgreSQL time controls due/lease/deadline decisions. New cycles currently allow five reservations and ten minutes from acceptance. These are conservative fixed phase 4 limits; phase 5 will centralize retry policy/settings. Recovery preserves `next_attempt_at`; it does not silently bring future work forward. Crash before reservation spends no dispatch budget, but remains bounded by cycle age. A reservation is not proof that bytes reached the receiver.

An old HTTP request can still complete after lease expiry. Fencing protects Relay's ledger, not remote effects. Receivers must keep their transactional inbox/effect contract. A crash after receiver commit but before Relay records acknowledgement can cause another dispatch with the same key; the receiver returns the original effect/result. Universal exactly-once delivery is not claimed.

Observed HTTP failures still terminate as DEAD_LETTER in phase 4, including retryable/UNKNOWN classifications. Automatic requeue is for expired ownership, not yet a general error-retry policy. Exponential jitter, Retry-After, circuit breakers and replay are later phases. A database outage can delay recovery; retained records recover when storage and the worker become available again, subject to the cycle deadline.

## Inspect and verify

`GET /api/v1/deliveries/{id}/history` returns ownership metadata, up to 100 attempt records and up to 100 transition entries, oldest first. Fields use database snake_case names. Attempts expose RESERVED, UNKNOWN or the completed adapter outcome and optional HTTP status. History distinguishes CLAIMED, RESERVED, COMPLETED, LEASE_EXPIRED, CYCLE_EXPIRED, ATTEMPTS_EXHAUSTED and CONFIGURATION_ERROR. Paginated investigation and replay controls are phase 6 work.

`./mvnw verify` runs the PostgreSQL ownership tests with dispatch disabled: competing claims/reservations, crashes before/after reservation, stale token/cycle/deadline checks, budget exhaustion, removed configuration, preserved future schedules and audit-write rollback.

`python3 scripts/verify-phase4-crash.py` requires the built JAR, JDK 21, Python 3 and running Compose. It stops only Relay, starts a local JVM on port 18080 with a temporary forwarding receiver, forwards to the real inventory service, and kills that JVM immediately after the receiver commits while withholding its response. It restores Compose and verifies UNKNOWN history, a new successful reservation and exactly one receiver effect under the original key. The script preserves its synthetic records/evidence and restores services in finally. Set JAVA_HOME if not using this workspace's local toolchain.

V4 upgrades legacy phase 3 IN_FLIGHT records without inventing missing attempt history: it records LEGACY_UNOWNED_RECOVERY and requeues them as unknown. Active legacy records receive the new ten-minute cycle window at migration. Delivered/dead-letter records are not replayed by the migration. The ownership constraint prevents an IN_FLIGHT row without both token and lease, or retained ownership on an inactive row.

## Scope checkpoint

The protocol remains an explicit ledger with four transaction operations rather than a workflow engine. Continue this design only while ownership tests remain comprehensible and passing. The single-instance runtime and competing-consumer database tests do not establish production multi-instance capacity, destination isolation or high availability. PostgreSQL storage remains the common failure domain.

## Phase 5 update

The ownership guards remain unchanged. Retryable/UNKNOWN completion now persists a RETRY_WAIT schedule, and unknown lease recovery uses jitter. Successful terminal completion preserves the prior due timestamp. Circuit deferrals do not reserve attempts, and bounded per-destination virtual-thread tasks replace the sequential phase4 loop. Budget/cycle defaults are configurable and snapshotted at intake. See [retry and isolation details](retries.md); phase4 statements above about terminal handling of every HTTP error and sequential calls are historical.
