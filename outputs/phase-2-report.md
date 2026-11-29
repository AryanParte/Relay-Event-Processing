# Phase 2 — canonical intake and atomic delivery intent

Completed and verified November 28, 2026. Phase 2 was explicitly authorized. This report describes executed behavior; later delivery and recovery phases remain unimplemented. All work stayed local, with no Git operations or publication.

## What works

- `POST /api/v1/events` accepts the documented order-created CloudEvent subset. It returns `202` only after PostgreSQL commits the event and both destination delivery records in one transaction.
- Repeating the same `(source, id)` and semantic content returns `200` with the original receipt. Different content under that identity returns `409`. A database uniqueness constraint arbitrates concurrent submissions.
- Inventory and notification requests are prepared locally, validated against their target schemas, and stored with exact body bytes, headers, method, relative path, content type, stable delivery key, and adapter/route/transform versions.
- Event listing, receipt lookup, and delivery detail APIs expose accepted work and prepared requests. Every delivery remains `PENDING`; this phase makes no outbound business calls.
- Strict UTF-8/JSON parsing, a streamed 256 KiB body bound, schema validation, and structured errors reject unsupported or malformed input. Schema resolution uses bundled resources only.
- The framework-independent preparation interface and two implementations establish the extension boundary. The existing dashboard now accurately describes intake availability and shows migration 2 and build stage `intake`.

The [API guide](../docs/api/README.md), [OpenAPI contract](../docs/api/openapi.yaml), and [example request](../examples/order-created.json) are checked in as local files. The running service also serves the contract at [localhost:8080/api/openapi.yaml](http://localhost:8080/api/openapi.yaml).

## Reliability decisions

The initial duplicate lookup happens before current event validation and routing. Thus an equivalent event remains resolvable after its route is removed. Equality uses PostgreSQL `jsonb` semantics, excluding only top-level `traceparent` and `tracestate`: object order and numerically equivalent JSON numbers do not matter, but array order and optional attribute presence do.

Preparation runs before the acceptance transaction and performs no network I/O. An `INSERT ... ON CONFLICT DO NOTHING RETURNING` arbitrates a race. A losing request uses a separate statement at `READ COMMITTED` to observe the committed winner, then applies the duplicate/conflict rule. Transaction commit occurs through the Spring proxy before the controller returns acceptance.

Prepared bodies are persisted as `bytea`, avoiding a later JSON reserialization changing outgoing bytes. Relay assigns each delivery an `Idempotency-Key`; receivers do not yet implement deduplication, so this is a stable identifier, not a side-effect guarantee. A lost response or storage error can make acceptance uncertain to the producer; retrying the same identity and content resolves that uncertainty.

## Executed validation

| Check | Result |
| --- | --- |
| Clean frontend build and Maven reactor verification | Passed; 28 backend tests, zero failures, errors, or skips. |
| Canonical intake tests against isolated PostgreSQL | 15 passed: acceptance and snapshots, semantic/trace duplicates, conflicts, route removal, simultaneous submissions, validation, body limits, rollback, outage and recovery. |
| Pure route/preparation tests | 4 passed: deterministic mappings, target validation, configuration rejection, immutable request data. |
| Existing compatibility, transport and foundation tests | 9 passed, including migration 2 and the updated system API. |
| Dashboard Playwright regression suite | 4 passed; refresh, failure/recovery, stale health, keyboard and mobile behavior. |
| Local Docker image build and startup | Passed; all four services healthy. |
| Existing database upgrade | V1 database upgraded to V2 without replacing the volume; successful V1 and V2 migration records retained. |
| Live HTTP checks | New `202`, duplicate `200`, conflict `409`, invalid data `422` with JSON Pointer paths, bounded-query/UUID errors, receipt/list/detail reads, media/charset/encoding errors and empty body verified. |
| OpenAPI | Validated as OpenAPI 3.1; actual receipt and delivery responses match schemas; served contract bytes match the source file. |
| Complete stack stop/start | Receipt, accepted time, delivery IDs, versions, keys and prepared requests persisted. Stored body SHA-256 values matched before/after. Duplicate intake still returned the original receipt. |
| Production browser check | Built SPA used the actual API, displayed intake/migration 2 and three healthy dependencies, with no page errors. |

The concurrency tests submit 12 identical requests (one `202`, eleven `200`) and ten mixed requests under one identity (one `202`, four `200`, five `409`). SQL row counts verify one event and two deliveries in each race. A PostgreSQL trigger rejects the second delivery insert to verify rollback of both the event and first delivery. Another test denies the isolated application role new connections and terminates its sessions, verifies `503` without a receipt, then restores access and retries the same identity.

An early outage test incorrectly expected instant recovery of every terminated pooled socket. It now allows a bounded recovery period, permitting only `503` until acceptance and verifying final SQL counts. A schema-path import and a browser locator ambiguity were corrected before the final passing runs. No failed checks are waived.

## Reproduce

Use JDK 21, Node 24, and running Docker. Dependency versions are unchanged from [phase 1](phase-1-report.md).

```sh
./scripts/build.sh
PLAYWRIGHT_BROWSERS_PATH="$PWD/work/playwright-browsers" npm --prefix dashboard run test:e2e
docker compose --env-file deploy/.env -f deploy/compose.yaml up --build -d --wait
./scripts/smoke.sh
curl -i http://localhost:8080/api/v1/events \
  -H 'Content-Type: application/cloudevents+json' \
  --data-binary @examples/order-created.json
```

The [root README](../README.md) covers initial credential setup; [dashboard instructions](../dashboard/README.md) cover browser installation. Repeating the example returns the original receipt. On this workspace the actual build used the local JDK/Node toolchains and Maven/npm caches under `work/`, without changing host defaults.

Evidence is retained under `work/logs/`: `phase2-build.log`, `phase2-dashboard-tests.log`, `phase2-compose-build.log`, `phase2-compose-up.log`, `phase2-smoke.log`, `phase2-runtime.log`, `phase2-contract-validation.log`, `phase2-http-errors.log`, `phase2-live-browser.log`, migration snapshots, `phase2-compose-restart.log`, and before/after delivery hashes. Scratch verification scripts and the persisted sample receipt are under `work/`; they are not an interview walkthrough or required runtime dependencies.

## Remaining boundaries

There is no dispatcher, receiver business effect, receiver idempotency inbox, retry scheduler, circuit-breaker delivery policy, dead-letter recovery, replay, or event operations UI yet. There are no ordering or exactly-once guarantees. Accepted work persists only while its PostgreSQL volume survives, and retained identities/data grow without automatic cleanup. Inspection APIs are local and unauthenticated.

Phase 3 is the next bounded roadmap item: single-attempt adapters, independent transactional receiver effects and deduplication, an external webhook normalizer, an extension example, and a minimal healthy dispatch path. Before any worker changes delivery states, replace the phase 2 event aggregate `PENDING` value with aggregation from its deliveries. Full crash/lease recovery and resilience remain subsequent phases. See [project state](relay-plan/project-state.md) for the handoff.
