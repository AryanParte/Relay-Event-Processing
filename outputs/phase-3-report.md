# Phase 3 — adapters, independent receivers and healthy delivery

Implemented and verified November 28, 2026. All changes remain local; no Git operations or publication occurred. Phase 4 and later phases remain unstarted.

## Delivered scope

- Public single-attempt `DeliveryAdapter` contract alongside pure request preparation. Inventory REST and generic JSON webhook adapters use the bounded runtime HTTP transport and the original frozen body/key.
- An independent `examples/adapter-example` Maven module demonstrates a new acknowledgement contract without dispatcher changes. Its runtime dependency is only the adapter API; registration and extension limitations are documented.
- Inventory and notification business endpoints validate their respective payloads and atomically persist inbox identity, stable acknowledgement and a simulated effect. Concurrent duplicates return the same result; changed request bytes under a key return 409. Both expose their latest 100 effects.
- `POST /webhooks/orders` normalizes ordinary order JSON using a required stable `X-Order-Event-Id` and configured source `urn:relay:webhooks:orders`. It uses the canonical intake path, without generating a changing event timestamp.
- Compose enables a single worker. Atomic claims commit before remote I/O. Success records DELIVERED; unsuccessful attempts remain DEAD_LETTER with an outcome and optional HTTP status. Event aggregates derive from destination states, including partial failure.
- Additive Relay V3 and receiver V2 migrations, API contract changes, extension documentation and local integration verification script.

## Verified evidence

The clean frontend/Maven build passed 32 tests (30 in Relay, two in the separate adapter example), with no failures/errors/skips. This includes the prior PostgreSQL intake/concurrency/rollback suite, new webhook identity tests and one-attempt adapter classification tests. Four Playwright regression tests passed.

The Docker stack upgraded and ran against the existing persistent database. `python3 scripts/verify-phase3.py` verified canonical delivery to both receivers, derived DELIVERED status, recorded acknowledgements, eight concurrent identical requests per receiver producing one effect and stable responses, changed-content conflicts, and webhook deduplication. Records are preserved for inspection.

A targeted PostgreSQL trigger rejected an inventory effect insert; the receiver returned failure and neither the inbox nor the effect persisted. The trigger was removed afterward. Both receiver processes were then restarted; resubmitting the saved requests returned the same effect IDs and exactly one effect per key remained.

Stopping inventory caused its delivery to remain DEAD_LETTER with UNKNOWN outcome while notifications delivered successfully. The aggregate event status was FAILED and both destination outcomes stayed inspectable. Inventory was restored. No automatic retry or replay was claimed.

OpenAPI 3.1 validation passed with webhook intake, outcome fields and separate event/delivery state enums. Build and runtime evidence is under `work/logs/phase3-*`; restart/rollback and failure scripts are under `work/`. The reusable stack integration check is [scripts/verify-phase3.py](../scripts/verify-phase3.py).

## Run and extend

Follow the [root README](../README.md) for setup and build. Compose starts receivers before enabling Relay delivery. Run `./scripts/build.sh`, then `docker compose --env-file deploy/.env -f deploy/compose.yaml up --build -d --wait`, and `python3 scripts/verify-phase3.py` with Python 3. These checks add synthetic data rather than resetting storage.

Read the [API guide](../docs/api/README.md), [OpenAPI document](../docs/api/openapi.yaml) and [adapter/receiver guide](../docs/adapters/README.md). Receivers are on configured ports 8081 and 8082 by default; inspect `/api/v1/effects`. The dashboard remains a health view; delivery inspection uses the API.

## Explicit limitations and phase 4 handoff

This is a single-attempt healthy-delivery worker, not the completed resilience engine. A crash after claim leaves IN_FLIGHT work stranded. Completion-write failures can leave an ambiguous remote outcome. No leases, reclaim scan, durable attempt history, automatic retry/backoff, circuit policy or replay endpoint exists yet. Phase 4 must add ownership tokens, lease expiry, fenced completion and crash recovery before making resilient-worker claims. Phase 5 adds retry policy; phase 6 adds guarded replay.

Phase 3 terminalizes unsuccessful attempts, including retryable HTTP classifications; it preserves the request and key for later recovery. Receiver identity compares exact bytes and endpoint, whereas producer intake compares semantic JSON. Different event identities can encode duplicate business intent. The two receivers own separate schemas/roles but share one PostgreSQL server/failure domain. Authentication, retention, cloud deployment and interview rehearsal remain outside this work.
