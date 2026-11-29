# Phase 9 — fault verification and bounded performance

Phase 9 is complete and verified. It implements deterministic receiver timeouts, network fault tests, process-loss verification and a bounded local workload. Phase 10 remains separately authorized. The user now authorizes a commit and pull request after every completed phase; this work is on codex/phase-9-faults-performance.

## Implementation

The receiver and local dashboard support TIMEOUT_BEFORE_COMMIT and COMMIT_THEN_TIMEOUT alongside HEALTHY and UNAVAILABLE. The first waits three seconds and returns 503 without entering the transaction. The second commits a new inbox/effect, then delays its response three seconds; identical duplicates return the existing result promptly. Relay's two-second deadline produces UNKNOWN, followed by ordinary persisted retries. The transaction winner flag identifies the first response, avoiding a separate in-memory deduplication cache. Changes of mode and receiver restart preserve committed effects.

The delays are bounded and outside database transactions. They occupy receiver request threads and are intended for small local fault cases. Mode is captured per request. In-flight requests keep that captured behavior after a mode change. Controls remain disabled by default, allowlisted through Relay and explicitly enabled only in the local Compose configuration. The API and frontend validators describe all four modes; OpenAPI is 0.9.0. No schema migration, worker scheduling change or permanent infrastructure service was added.

The Toxiproxy test dependency follows the existing Testcontainers 2.0.5 BOM. The 2.12.0 image is pinned to a multi-architecture digest. Network tests use real PostgreSQL and the real Relay worker, with a small HTTP receiver behind Toxiproxy. They verify downstream response latency after a receiver result and complete proxy disconnection, healthy notification progress, UNKNOWN history and recovery after fault removal. The separate receiver tests and live checks verify the persistent inbox/effect transaction.

## Verified fault evidence

The clean frontend/backend build passed **86 backend tests**: 79 Relay, 5 receiver and 2 adapter-example tests, with zero failures, errors or skips. The focused new fault suites passed 7 tests before the full run. **13 browser tests** passed, including both new controls, observed mode feedback and 320px overflow checks. Production controls rendered without browser errors at desktop and 320px; the [controls screenshot](phase9-controls.png) was inspected. OpenAPI 0.9.0 and the actual demo response validated; the packaged specification matched source.

The live script passed all five scenarios against the existing Compose stack:

| Scenario | Observed result |
| --- | --- |
| Healthy order | Both destinations acknowledged with one effect each. |
| Timeout before commit | UNKNOWN inventory attempt, no pre-commit effect, healthy sibling progress and automatic recovery after restoring healthy. |
| Commit then timeout | UNKNOWN then ACKNOWLEDGED; repeated receiver requests with one effect. Restarting inventory and enabling the fault again still returned the stored result promptly for the existing key. |
| Four 503 failures and replay | Each inventory delivery exhausted five 503 attempts. Circuit deferrals occurred. Replay preserved frozen requests, keys and versions; successful notification history stayed unchanged. Repeating accepted replay commands after success returned the original receipts. |
| SIGKILL after receiver commit | At the kill, two inventory deliveries were IN_FLIGHT with reserved attempts and two were PENDING; all four notifications were delivered. Restart retained lease-expiry/UNKNOWN history and delivered every destination with one effect per key. |

The live verifier submitted 11 events, retained all histories and restored both receivers to HEALTHY. Before the workload there were 43 total events, 86 deliveries, 136 reservations, zero active deliveries and one preexisting dead letter. All phase9 fault events recovered. The script never rewrites Relay statuses or clears inboxes. Restarts use existing containers, retaining the optional monitoring configuration.

## Workload and evidence

The bounded baseline uses 1,000 unique events at 5 offered events/s with at most 8 concurrent intake requests, then reconciles every delivery and receiver effect. All 1,000 events were accepted, all 2,000 deliveries acknowledged in 2,000 reservations, and each receiver recorded exactly 1,000 effects. The run completed accounting in 200.23 seconds. Acceptance p50/p95 was 9.68/44.25 ms; individual-delivery p50/p95 was 152.56/286.60 ms; both-destination completion p50/p95 was 153.48/293.47 ms. Sampled active work peaked at 9 deliveries and oldest-active age at 1.62 seconds. Sampled pool usage peaked at 4/8 with no pending borrowers or connection timeouts. Read-only lookup/due/history plans used indexes. These observations did not justify worker or database tuning at this load. See [the performance report](phase-9-performance.md) and [compact measurements](phase-9-measurements.json). This is a stated-load measurement, not a maximum-throughput or enterprise-scale claim.

Reproduction and precise fault semantics are in the [fault/workload guide](../docs/reliability/fault-verification.md). Raw local evidence:

- work/logs/phase9-clean-build.log and phase9-fault-tests.log.
- work/logs/phase9-browser-tests.log and phase9-browser-qa.log.
- work/logs/phase9-compose-build.log and phase9-compose-start.log.
- work/logs/phase9-live-faults.log and work/phase9-fault-evidence.json.
- work/logs/phase9-benchmark.log and work/phase9-benchmark-evidence.json.

Verification source is committed: [live faults](../scripts/verify-phase9-faults.py), [workload](../scripts/benchmark-local.py), [shared local helpers](../scripts/local_checks.py), [network tests](../relay-app/src/test/java/org/relay/app/dispatch/NetworkFaultIntegrationTest.java), and [receiver tests](../demo-services/src/test/java/org/relay/demo/ReceiverControlsIntegrationTest.java).

## Remaining boundary

These checks demonstrate retained accepted work and deduplicated effects in the implemented receivers. They do not establish universal exactly-once delivery, guaranteed eventual success, event ordering, multi-instance production readiness or survival of database-volume loss. The simulator deliberately delays an acknowledgement rather than claiming a TCP response can never arrive. The bounded workload does not establish saturation capacity.

Phase10 remains final documentation, CI configuration and handoff. No interview rehearsal is required. The phase9 commit/PR is authorized; merging or public deployment is not part of this request.
