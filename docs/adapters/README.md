# Adapter and receiver contracts

Phase 3 supplies pure preparation and one-attempt delivery interfaces in `relay-adapter-api`. `RequestPreparer.prepare` converts validated canonical JSON into an immutable `PreparedRequest`. It must perform no I/O. Its ID/version and route version are frozen with the body bytes. Bump the version when changing interpretation; retain historical versions while old work exists.

`DeliveryAdapter.deliver` receives the frozen request and runtime transport. It invokes transport once and returns ACKNOWLEDGED, RETRYABLE, or TERMINAL with the observed HTTP status. It must not rewrite identity, schedule retries, mutate database state, or log payloads. Exceptions indicate potentially ambiguous outcomes. The built-in inventory and JSON webhook adapters require HTTP 200. Redirects are terminal; selected transient statuses are classified retryable. Phase 3 preserves every unsuccessful attempt as DEAD_LETTER, including retryable/unknown outcomes; later phases implement scheduling and recovery.

The runtime resolves adapter ID/version through Spring beans, resolves destination IDs to configured addresses, and enforces the existing full-body HTTP deadline and response bound. Register a new implementation as a `DeliveryAdapter` bean and a corresponding `RequestPreparer` bean; add a versioned route to routes.yaml and trusted destination configuration. No dispatcher switch on adapter IDs is required. This MVP has a fixed two-destination address map; extending destinations currently requires application configuration code, not dynamic plugins.

The independent Maven module [adapter-example](../../examples/adapter-example/) depends only on the public adapter API at runtime. Its audit adapter recognizes HTTP 204 and is not activated in the default application. Its tests demonstrate extension, unchanged request identity and exactly one transport invocation. Run all contract checks with `./mvnw verify` from the root.

## Receiver semantics

Inventory exposes `POST /api/v1/reservations` with application/json (`orderId`, `items`). Notifications exposes `POST /api/v1/notifications` with application/cloudevents+json (the accepted envelope). Each process exposes only its configured business endpoint, plus `GET /api/v1/effects` (latest 100 effects). They use separate roles and schemas on the same local PostgreSQL server.

Both require an `Idempotency-Key` containing 1–256 ASCII letters, digits, periods, underscores, colons or hyphens. The receiver fingerprints the endpoint and exact UTF-8 body bytes with SHA-256. Numerically or structurally equivalent reserialized bytes are deliberately different; Relay always retains its original bytes. In one transaction the receiver inserts its unique inbox key, persists a stable result and records its effect. Concurrent duplicates wait on the unique key, reread the committed result and return the same HTTP 200 result. Changed bytes under that key return 409. A failed effect insert rolls back the inbox too. Retention of both records is required for deduplication; there is no automatic purge.

`effectId` identifies a durable simulated reservation or received notification. These are simple effect ledgers, not a stock-management system or an email provider. Distinct producer identities can represent duplicate business intent; this contract does not detect that.

## Run and inspect

Compose enables `RELAY_DISPATCH_ENABLED=true`; plain JVM execution defaults to disabled unless explicitly enabled. One worker claims one PENDING record atomically, commits, sends HTTP, then records DELIVERED or DEAD_LETTER plus `lastOutcome` and `lastHttpStatus`. No DB locks span remote I/O. Event aggregate status is PENDING, PROCESSING, DELIVERED, or FAILED (at least one dead letter). All individual destination states remain visible.

The phase 3 worker has no lease, retry schedule or automatic recovery for a crash after claim. Such work remains IN_FLIGHT. Failed work is preserved but cannot yet be replayed. This is the healthy delivery stage, not the completed resilience engine; do not operate multiple production instances or claim automatic crash recovery.

Run `python3 scripts/verify-phase3.py` against the local running stack. It creates persistent synthetic records and verifies both deliveries, per-receiver concurrency/conflicts, and webhook deduplication. It respects configured ports in deploy/.env. Python 3 is needed only for this check.

## Phase 4 update

The phase 3 worker limitation above is historical: [durable ownership](../reliability/ownership.md) now provides token/lease fencing, reserved attempt history and recovery after process loss. Adapters still execute one call per reservation; repeated recovered attempts preserve their original request bytes and key. HTTP error retry policy and replay remain later phases.

## Runtime tracing headers

Phase7 adds per-attempt W3C trace propagation. Reserve `traceparent`, `tracestate` and `baggage` for the runtime; do not make them identity-affecting business headers. Relay replaces the trace headers and drops stored baggage at transport time. Frozen body bytes, business headers and receiver idempotency keys remain unchanged. Receivers use the HTTP context, including on replay, rather than treating a frozen event envelope's original context as the current attempt.
