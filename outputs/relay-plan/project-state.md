# Relay project state and session handoff

Updated November 28, 2026 (local time). Phases 1–9 are complete and verified. **Phase 10 is complete and locally verified:** current documentation, CI and publication handoff. The user requested a commit and PR when done. Interview rehearsal remains deprioritized.

## Authorization and publication

The user authorized committing, pushing and opening a PR after each completed phase in [AryanParte/Relay-Event-Processing](https://github.com/AryanParte/Relay-Event-Processing), superseding the initial Git prohibition. Use `codex/` branches and target `main`; do not merge, deploy publicly, change unrelated repositories or infer new feature scope. Keep credentials, caches, generated files and raw `work/` evidence local. Source/build files belong at the root and deliberate reports under `outputs/`. Relay remains independent of Nexus.

Phase 9 PR [#1](https://github.com/AryanParte/Relay-Event-Processing/pull/1) was merged by the user. Phase 10 branch `codex/phase-10-documentation-ci` starts from main merge commit `d8b782bf6ee468a42ddfecf72dcadc1648249418`. The phase 10 handoff uses this branch for its commit/PR against main. Inspect its PR/check status on GitHub before subsequent work; do not assume it has been merged.

## Current implementation

- Java 21 / Spring Boot 4.2.0 modular application with explicit JDBC/Flyway and PostgreSQL 18.7. Modules: `relay-adapter-api`, `relay-app`, `demo-services`, `examples/adapter-example`. React/TypeScript SPA is packaged into Relay.
- Canonical CloudEvents JSON and `POST /webhooks/orders` ingress; strict bounded parsing, local schema validation, pure deterministic transformations, semantic producer deduplication and atomic fan-out. Identical `(source,id)` retries resolve before current routing/admission; changed content conflicts. Webhooks use stable `X-Order-Event-Id` and source `urn:relay:webhooks:orders`.
- Frozen destination requests, versions and stable receiver keys; reusable preparation and single-attempt delivery interfaces. REST inventory and JSON webhook notifications; separate audit extension example. Third destinations require explicit configuration/code work, not merely installing a plugin.
- Durable token/lease ownership, guarded attempt reservation and completion, unknown-outcome recovery, persistent jitter/Retry-After schedules, bounded budgets/deadlines, per-destination circuits/capacity. Defaults: two tasks per destination, 250 ms poll, 500 ms connection / 2 s full exchange deadline, 10 s lease, five reservations per 10-minute cycle, backoff base 1 s / cap 8 s, four-call / 50% breaker with 5 s open interval and one half-open probe.
- Independent receiver inbox/effect transactions: identical endpoint/body bytes under the same key return the committed result; conflicting content returns 409. Restart retains inbox/effects. These are simulated reservations/notifications, not business fulfillment.
- Delivery/history search and transactional replay with globally idempotent command UUID and expected cycle. Repeated accepted commands return the original receipt even after success. Replay preserves frozen bytes/key/versions and successful siblings. History collections paginate independently; live offset pages can shift.
- Structured logs, persisted trace context, attempt/receiver spans and replay links, bounded-label metrics, durable overview and approximate admission guard. Optional Prometheus/Grafana/Tempo; telemetry is best effort and does not control processing.
- Operational UI: Overview, Events, Deliveries, Dead letters and Local controls. Saved intake/replay commands preserve identity across uncertain responses; stale reads disable new replay. Browser storage is single-operator convenience.
- Four real receiver modes: HEALTHY, UNAVAILABLE, TIMEOUT_BEFORE_COMMIT and COMMIT_THEN_TIMEOUT. Fixed 3 s delays are outside transactions. Only the insert winner delays after commit; duplicates return promptly. Controls/counters are process-local and reset at restart.

Authoritative guides: [architecture](../../docs/architecture.md), [full reliability contract](architecture.md), [API](../../docs/api/README.md), [adapters](../../docs/adapters/README.md), [ownership](../../docs/reliability/ownership.md), [retries](../../docs/reliability/retries.md), [replay](../../docs/reliability/replay.md), [observability](../../docs/observability/README.md), [testing](../../docs/testing.md), [runbook](../../docs/operations/README.md). OpenAPI remains 0.9.0; Relay schema V6 and receivers V2. Phase 10 introduces no runtime API/schema changes.

## Runtime and local tooling

Default stack is `relay-local`: Relay 8080, inventory 8081, notifications 8082, PostgreSQL 15432. Optional monitoring uses Grafana 3000, Prometheus 9090, Tempo 3200. All bindings are loopback. Compose enables dispatch and local controls; plain JVM execution defaults both off. Include the observability overlay on `up` commands to retain exporters. Ordinary down/restart preserves volumes. Do not delete existing development volumes to verify reset.

Ignored `deploy/.env` holds local credentials; never print or publish it. Other projects share Docker; scope actions to the intended Compose project. The phase 9 development ledger ended with 1,043 events, 2,086 deliveries, 2,136 reservations, nine replays, zero active and one preexisting dead letter; both receivers were restored HEALTHY. This is a recorded snapshot, not a claim about subsequent user activity.

Local tools are under `work/toolchains`: Zulu JDK21 and Node24.22.3. Maven wrapper/cache are under `work/maven-user-home` and `work/maven-repository`; npm cache under `work/npm-cache`; browser binaries under `work/playwright-browsers`. Host Java23/Node20 are unsuitable for the pinned build. Use normal JDK21/Node24 installations elsewhere; the README does not depend on this workspace's scratch tools.

## Completed milestone evidence

| Phase | Implemented boundary | Executed evidence |
| --- | --- | --- |
| [1](../phase-1-report.md) | Foundation/dependency compatibility | Clean builds, 9 backend / 4 browser tests, four-service startup, schema isolation and restart |
| [2](../phase-2-report.md) | Intake and atomic fan-out | 28 backend / 4 browser tests, concurrent identity handling, rollback, storage failure, persistence and OpenAPI |
| [3](../phase-3-report.md) | Adapters and independent receivers | 32 backend / 4 browser tests, actual delivery, duplicate/conflict, rollback/restart and webhook |
| [4](../phase-4-report.md) | Ownership and crash recovery | 41 backend tests, actual JVM loss after receiver commit, UNKNOWN recovery and preserved due times |
| [5](../phase-5-report.md) | Retries and isolation | 58 backend / 4 browser tests, real outage/recovery, circuit behavior and crash regression |
| [6](../phase-6-report.md) | Investigation and replay | 69 backend / 4 browser tests, replay races/rollback/restart, preserved requests and sibling history |
| [7](../phase-7-report.md) | Observability | 76 backend / 4 browser tests, actual linked traces, monitoring outage isolation and restart totals |
| [8](../phase-8-report.md) | Operational UI | 81 backend / 11 browser tests, live browser 503 → dead letter → replay, desktop/mobile verification |
| [9](../phase-9-report.md) | Deterministic faults and measurement | 86 backend / 13 browser tests, Toxiproxy, real pre/post-commit delays, receiver restart, four replays and SIGKILL recovery |

Phase 9's [performance report](../phase-9-performance.md) and [measurements](../phase-9-measurements.json) account for 1,000 accepted events at 5 offered events/s, all 2,000 delivered requests and 1,000 effects per receiver. Acceptance p95 44.25 ms; both-destination completion p95 293.47 ms. One-second pool/queue samples and post-drain query plans did not justify tuning. This is not a maximum-throughput claim. Raw phase evidence stays under ignored `work/`; published reports distinguish actual measurements from research.

## Phase 10 completion and handoff

Current guides remove contradictory historical status statements, including a stale OpenAPI description. Added architecture/sequence diagrams, extension checklist/example guide, testing/maintenance guide, operations/recovery/reset runbook and SHA-pinned GitHub Actions workflow. The workflow builds/tests Java and UI, validates Compose, smoke-checks packaged containers and retains test reports. No license is invented; README states that no project license has been selected.

Executed local evidence: clean root build passed all 86 backend tests (zero failures/errors/skips); final browser run passed all 13. Initial concurrent browser run had two timeouts during long stalls; logs/traces were retained and no product/test code changed for the successful rerun. Actionlint, workflow YAML/pins, OpenAPI validation, shell syntax, documentation targets and whitespace checks passed.

A clean source copy built and started its own four-service Compose stack without prior build products. Setup produced owner-only credentials and preserved them on repeat. An initial temporary port collision was resolved by choosing free ports, without changing the unrelated service. The final isolated project was `relay-phase10-handoff` at ports 28080/28081/28082/25432; optional monitoring used 13000/19090/13200. Real intake/duplicate, 503 exhaustion, immutable per-destination replay, same-command replay retry, sibling isolation, stop/start identity/effect persistence, monitoring startup and complete isolated volume reset all passed. Its two events/four deliveries/nine reservations/one replay were fully accounted for before reset. Reset accepted the old identity as new, demonstrating loss of deduplication history. The temporary project and its volumes are removed. Existing `relay-local` totals remained unchanged at the phase 9 snapshot above.

See [phase 10 report](../phase-10-report.md); local logs use `work/logs/phase10-*`, isolated evidence `work/phase10-handoff-evidence.json`. GitHub CI results are recorded on the phase 10 PR checks, separately from these macOS/arm64 results. Publication is authorized; PR merging and license selection remain the user's decisions. All ten roadmap chunks are complete. There is no next authorized runtime phase.

## Limits and optional follow-up

No universal exactly-once processing, ordering, guaranteed eventual success, cross-service atomicity, public authentication, automatic retention or production multi-instance qualification. Database volume loss loses history. Receiver deduplication requires retained inbox/effects. Producer dual writes and duplicate business intent under new IDs remain upstream responsibilities. Admission is approximate; circuits/capacity/counters are process-local; traces may be dropped. No managed backup/restore tooling exists.

The ten-phase MVP is complete; no further runtime work is implied. Optional future scopes include Kafka ingress, a different-protocol Camel adapter, producer outbox, retention, measured scaling or separately designed OCI/public deployment. Leave PR merging and license selection to the user.
