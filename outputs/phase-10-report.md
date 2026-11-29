# Phase 10 — documentation, CI and handoff

Scope: finish the ten-phase MVP's developer/operational documentation and automated verification configuration. The user explicitly authorized a commit and pull request. Interview rehearsal remains excluded. No new delivery behavior, schema migration, API shape or runtime service is introduced.

## Delivered

- A current README covering the functioning platform, quickstart, example intake, verification, measured performance and precise reliability limits.
- Architecture and sequence diagrams for atomic fan-out, independent receiver transactions and unknown-outcome recovery; a concise decision table linked to the original research.
- API, adapter, ownership, replay and observability guides reconciled with the implemented behavior. Removed stale claims that dispatch/retry/replay were unimplemented, including an OpenAPI description. The contract version remains 0.9.0 because this changes description text only.
- A concrete extension checklist and independent audit-adapter guide, including the matching preparer/adapter ID/version convention and the fixed destination-map limitation.
- Testing/maintenance instructions and a runbook covering diagnosis, uncertain responses, per-delivery replay, persistence, deliberate full reset and troubleshooting.
- A GitHub Actions workflow with SHA-pinned actions, read-only repository permissions, JDK21/Node24, clean frontend/backend verification, PostgreSQL/Toxiproxy integration tests, Chromium tests, Compose configuration checks and packaged runtime smoke checks. Ephemeral CI volumes are cleaned and test evidence retained for seven days.
- Current project-state/roadmap handoff; no invented project license. README makes the unselected license explicit.

## Executed local validation

The clean root build passed 86 backend tests (79 Relay, five receiver, two adapter example), with zero failures, errors or skips. The browser suite passed all 13 checks on rerun. The first concurrent run passed 11/13 and had two timeout failures during unusually long stalls while Java/Docker builds were active; no product/test code changed for the rerun. Initial failure evidence is retained locally, and no unproven browser defect/root cause is asserted.

OpenAPI 3.1 validation, actionlint 1.7.7, workflow YAML/action-pin checks and shell syntax checks passed. Action commits were resolved from their upstream version refs; actionlint's downloaded binary was verified against the upstream release checksum.

A fresh source copy excluded Git metadata, credentials, dependencies and build products. The README container build passed without host build outputs. `setup-local.sh` generated mode-0600 credentials and a repeated invocation preserved them. Both Compose configurations validated. An initial temporary port choice collided with an unrelated local service; only the temporary Relay ports were changed, and startup then passed.

The isolated `relay-phase10-handoff` project used application ports 28080/28081/28082, database 25432 and monitoring 13000/19090/13200. Its checks passed:

1. Core packaged readiness, system/dependency status, receiver identity endpoints and SPA root.
2. Checked-in example returned 202, delivered to both receivers, and repeated as 200 with the same receipt. Served OpenAPI bytes matched the corrected source.
3. Inventory 503 exhausted its five attempts while notifications succeeded. Restoring health and replaying inventory delivered the event with unchanged frozen request, key and versions; sibling history stayed unchanged. Repeating the replay returned its original receipt.
4. Before shutdown: two events, four delivered destinations, nine reservations, one replay, zero active/dead-letter work and two effects per receiver. Full core down/up preserved identities and effects; duplicate intake still resolved the original event.
5. Optional overlay startup passed with Grafana database health, a Prometheus query and Tempo readiness. The existing event ledger remained available.
6. Full isolated `down --volumes` removed all project volumes. A new startup had zero events, and the old example identity returned 202 with a new receipt. Final cleanup removed the temporary containers/network/volumes.

The original `relay-local` ledger remained at 1,043 events, 2,086 deliveries, 2,136 reservations, nine replays, zero active and one preexisting dead letter. No existing development volume or unrelated project's service was changed. Documentation file-link validation checked 179 local targets without missing files; Git whitespace checks passed. Credentials, scratch tools and build output remain ignored.

## Commands and evidence

- `./scripts/build.sh` with JDK21/Node24 and the existing local Maven cache override: `work/logs/phase10-build.log`.
- `CI=true npm --prefix dashboard run test:e2e`: final `work/logs/phase10-browser-recheck.log`; first-run log and traces retained in `work/logs/phase10-browser-tests.log` and `work/phase10-initial-browser-failure/`.
- Fresh source Docker builds: `work/logs/phase10-fresh-start.log` (port collision) and `work/logs/phase10-fresh-start-retry.log` (success).
- One-off isolated runbook harness: `work/phase10-handoff-check.py`, `work/logs/phase10-handoff-check.log` and `work/phase10-handoff-evidence.json`. It exercised the documented Compose, intake and replay operations and deleted only its own temporary volumes. It is local verification material, not an additional supported public script.
- `actionlint .github/workflows/ci.yml`, YAML/action SHA checks, OpenAPI validator, `sh -n` for setup/build/smoke, Markdown target checks and `git diff --check` passed.

These results were executed locally on macOS/arm64. GitHub runner results are separate and appear on the phase 10 PR checks; this local report does not substitute for a remote CI run. The workflow runs the established checks on Ubuntu 24.04 and performs no deployment. The user authorized committing/pushing this phase and opening a PR; merging remains their decision.

## Completion and limits

All ten MVP phases are implemented and locally verified. Runtime behavior and the phase 9 measured baseline are unchanged. The 1,000-event workload and broad SIGKILL fault suite were not repeated for documentation changes; the earlier reports retain their actual evidence. No further feature work is implied. License selection remains with the user; public authentication, automatic retention/backups, broker integrations and production scaling remain separate future scopes.
