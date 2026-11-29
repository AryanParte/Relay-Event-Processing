# Phase 8 — operational dashboard and local controls

Completed November 28, 2026. Phase 8 is implemented and verified locally. Phase 9 and phase 10 remain unstarted and require a new user request. No Git operations or publication occurred.

## Delivered

The Relay-served React SPA now provides Overview, Events, Deliveries, Dead letters and Local controls. It reads durable ledger counts and process-local circuit/capacity counters, searches accepted events by source/producer/receipt identity, filters delivery state/destination/event, and shows each destination independently. Delivery investigation includes frozen outbound request/versions/key, cycle budgets/deadlines, next eligible time, attempts with HTTP outcomes and trace IDs, lifecycle transitions and replay receipts. Each history collection has its own pagination.

Sample orders use the canonical event API. A dead-lettered delivery can be replayed from its detail page; the UI distinguishes acceptance of replay from successful delivery. The exact pending order and replay command are saved before submission and reused after uncertain responses or reload. Loading, empty, malformed-response, connection-failure and stale-data states are explicit. Navigation cancels obsolete reads; reads poll without overlap per resource. Desktop and mobile layouts preserve keyboard access and allow wide tables to scroll.

Receiver controls are disabled by default and explicitly enabled by the local Compose file. Relay uses a fixed configured inventory/notifications allowlist and its existing bounded HTTP transport. HEALTHY and UNAVAILABLE are the only implemented modes. UNAVAILABLE returns503 before the inbox/effect transaction; changing mode never assigns Relay delivery statuses. Request counts are distinct from persistent receiver effects. Mode/counters reset on receiver restart, inboxes/effects do not. Readiness, business fault mode and circuit state are distinct observations.

The API adds literal case-insensitive event search, aggregate-status filtering, an event-page hasMore flag, and local-control endpoints. OpenAPI is version0.8.0. Schema versions remain Relay V6 and receiver V2; no migration or new runtime service was added.

## Verification

| Check | Result |
| --- | --- |
| Clean root build | Frontend typecheck/production build and Maven clean verify passed |
| Backend tests | 81 passed: 77 Relay, 2 receiver, 2 adapter example; zero failures/errors/skips |
| Final affected API check | 3 foundation/API tests passed after adding structured missing-query errors |
| Final browser suite | 11 Playwright tests passed |
| Container build/start | Updated local Relay/receiver images built; base and optional monitoring stack healthy |
| API contract | OpenAPI3.1 validation, actual event-page/demo/overview response schemas, packaged source-byte match passed |
| Live principal journey | UI submission, inventory503 exhaustion, dead-letter inspection, restoration, UI replay and successful delivery passed |
| Live invariants | Five failed attempts retained; original outbound request/key/versions unchanged; notification history unchanged; one effect per receiver; repeated replay returned200 |
| Visual/browser QA | Production desktop/recovery/mobile views inspected; no page errors; mobile no page overflow |

The live test accepted event `07a11dbd-cb41-48b5-81fd-bc122bae614d` and recovered inventory delivery `8cc7e8d0-1e1e-4272-8f2a-b74da85c1c0d`. Cycle1 exhausted five HTTP503 attempts. The UI replay started cycle2 and its first attempt was acknowledged. Notifications had already succeeded and were not replayed. The same replay command was then repeated after success and resolved to its original receipt. Both receiver ledgers contained one effect for their respective stable keys. Both receivers were restored to HEALTHY in cleanup.

Browser tests cover event search/empty results/page navigation, receipt-to-delivery investigation, payload disclosure, uncertain replay retry across reload after delivery completion, stale-read replay disabling/recovery, uncertain order acceptance with exact identity retry, receiver-mode calls, malformed responses, explicit loading/disabled controls, dependency health, keyboard skip navigation and 320px layouts. The receiver integration test proves503 creates no inbox/effect, restoring health permits processing, repeats return the same semantic result and a changed body under the same key conflicts. Gateway tests cover allowlisting, unknown receiver state and ambiguous control failures. Event search tests cover literal wildcard behavior, source/UUID/case matching, status filters and pagination.

An initial receiver test compared raw JSON serialization order. It was corrected to compare parsed JSON, since PostgreSQL jsonb preserves the result semantically rather than its field order. The final clean build passed. No production behavior was changed to accommodate the test.

## Evidence and reproduction

- [Dashboard guide](../dashboard/README.md) — setup, controls, retry identities, constraints and checks.
- [Live verifier](../scripts/verify-phase8-dashboard.mjs) — browser actions against real services, read-side invariant checks, cleanup and evidence export.
- [Overview screenshot](phase8-overview.png), [dead letter](phase8-dead-letter.png), [recovered delivery](phase8-recovered.png), [mobile overview](phase8-mobile.png).
- `work/phase8-dashboard-evidence.json` — exact live histories, replay command and receiver effect counts.
- `work/logs/phase8-clean-build.log`, `phase8-final-api-tests.log`, `phase8-final-browser-tests.log`, `phase8-live-dashboard.log` — executed test evidence.
- `work/logs/phase8-final-compose-build.log` and `phase8-final-compose-start.log` — final local runtime refresh.

## Limits and remaining work

This is a single-operator local dashboard. Browser storage is a convenience for retry identity; clearing it, changing origins/profiles, or simultaneous tabs can lose coordination. The API's idempotency and expected-cycle checks remain authoritative. Offset pagination is live and can shift as new work arrives. Literal substring search scans retained metadata and is suitable for small MVP datasets. Different polled resources are not one globally atomic UI snapshot; their server-side transactions and guards enforce correctness.

The local APIs have no authentication and must retain the supplied loopback bindings. Fault switches affect all requests to that receiver; already-admitted transactions can still finish. A successful mode PUT does not replay dead letters. Request counters and circuit state reset with their processes. The UI shows trace IDs for lookup; embedded tracing charts are unnecessary because optional Grafana already provides them.

Phase9 remains expanded simulator delays/commit-then-response-loss, targeted network/process-fault verification and bounded performance measurements. Phase10 remains final documentation and manual publication handoff. Neither was started. Interview rehearsal remains deprioritized.
