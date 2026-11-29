# Phase 6 — dead-letter investigation and replay

Completed and verified November 28, 2026. All development remains local.

## Delivered

- Filtered delivery search, including DEAD_LETTER, destination and event filters; bounded pages with deterministic ordering.
- Independently paginated attempts, transitions and replay receipts, with current cycle/ownership metadata and one consistent database snapshot per history response.
- Strict bounded JSON replay commands using a global operator request UUID and expected cycle.
- V5 migration for persisted replay receipts and linked audit history. Replay receipt, cycle reset and transition history commit atomically.
- Duplicate command resolution before current eligibility, including after success. Distinct concurrent commands cannot create multiple active cycles.
- Frozen request bytes, versions, destination and receiver key retained; successful siblings untouched; old workers remain fenced.
- Updated OpenAPI and [replay contract](../docs/reliability/replay.md), plus a repeatable real-service verification script.

## Executed evidence

- Focused tests: 11 new replay integration tests and 2 foundation tests passed against PostgreSQL Testcontainers.
- Clean frontend/backend build: **69 backend tests, zero failures/errors/skips**. Log: `work/logs/phase6-build.log`.
- Browser regression: **4 passed**. Log: `work/logs/phase6-browser.log`.
- Local container build and V4-to-V5 upgrade passed. All 20 preexisting delivery identities, body hashes, headers, receiver keys and adapter versions were preserved. Comparison snapshots: `work/phase6-before-migration.json` and `work/phase6-after-migration.json`.
- `python3 scripts/verify-phase6-replay.py` passed against the real local stack. Inventory was stopped until five real attempts exhausted the budget. Notifications delivered independently. The dead letter and exact history survived a Relay restart. Eight identical concurrent replay requests returned one202 and seven200 responses with the same receipt. Inventory recovered in cycle2; original request fields/key and notification history remained unchanged. Both receivers had exactly one effect for their delivery key. A new replay against success returned409. A second Relay restart retained both history and the original replay receipt. Logs: `work/logs/phase6-live-replay.log`; evidence: `work/phase6-replay-evidence.json`.
- OpenAPI 3.1 specification validation, exact packaged contract comparison, and schema validation of live delivery search/history and replay receipts passed. Log: `work/logs/phase6-contract.log`.
- Final Compose state: Relay, PostgreSQL, inventory and notifications are running and healthy; Relay schema V5, receivers V2. The persistent volume was preserved.

## Scope and limits

This phase implements operational APIs. The dashboard still shows dependency health; the replay UI remains phase8. Search pages are live offset views and can shift as filter membership changes. No automatic retention or public authentication is added. Replay takes a new bounded budget/deadline from current policy, preserves historical preparation, and can return to DEAD_LETTER when its old adapter/destination is unavailable. It never silently reroutes to a new adapter version. Logical receiver identity must be preserved by configuration owners. The guarantee depends on retained receiver inbox/effect records and does not provide universal exactly-once processing.

No Git operations or publication occurred. Phase7 requires separate authorization.
