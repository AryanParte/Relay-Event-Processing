# Phase 7 — observability and operational controls

Completed and verified November 28, 2026. All development remains local.

## Implemented

- V6 persisted original/cycle trace context, attempt trace/span references and replay trace references, separate from frozen request data.
- Explicit asynchronous context restoration, attempt spans and HTTP propagation, receiver spans and replay links to original acceptance.
- Structured committed-operation logs with event/delivery/attempt/cycle and trace correlation, without payload logging; application log rotation.
- Bounded-label intake, transition, dispatch, outcome, latency, timeout, capacity and circuit metrics. Committed-transition counters run after transaction commit.
- Database-backed overview API and periodically cached ledger gauges. Database observation failure produces unavailable/NaN metrics rather than false zeroes.
- Approximate active-delivery admission limit (default10000), preserving duplicate resolution at capacity and atomic rejection of new intent.
- Optional pinned Prometheus3.16.0, Grafana13.3.2 and monolithic Tempo3.1.1 stack with provisioned sources/dashboard and persistent local volumes. Core delivery has no monitoring-service startup dependency.
- Updated OpenAPI0.7.0, troubleshooting/operations guide and repeatable verification script.

## Executed checks

- Clean frontend/backend build passed. Final backend verification passed **76 tests, zero failures/errors/skips**; browser regression passed **4 tests**. Logs: work/logs/phase7-build.log, phase7-backend-final.log and phase7-browser.log.
- Seven new PostgreSQL/HTTP observability tests cover trace persistence, replay links, capacity handling including concurrent duplicates, rollback-safe metrics, unavailable gauge behavior, metric labels and structured correlation logs.
- Two scheduler threads keep gauge refresh from serializing with worker polling. The affected observability and resilient-worker suites passed 14 tests after this configuration change: work/logs/phase7-scheduler-check.log.
- An observed duplicate MDC/fluent log key collision was corrected and regression-tested; final backend logs have no appender failures.
- Container build and V5-to-V6 migration preserved all 22 preexisting frozen deliveries: event/delivery identities, keys, body hashes, headers and adapter versions.
- Live initial checks proved three-service traces, linked replay after real retry exhaustion, Grafana/Prometheus queries and delivery of four events to both receivers while telemetry storage was stopped. The recovery test was corrected to wait for Tempo readiness before submitting the post-recovery trace: the previous early trace was lost during startup, consistent with best-effort export. The retrying readiness probe also tolerates transient connection resets during container startup. The final complete rerun passed.
- Final `python3 scripts/verify-phase7-observability.py` passed every stage against the final application images: exported intake/attempt/both-receiver trace; real inventory outage and dead letter; replay trace linking to original acceptance with unchanged sibling history and one receiver effect; Prometheus/Grafana queries; four events delivered to both receivers while Tempo/Prometheus were stopped; export recovery after readiness; durable totals/history across Relay restart. Log: work/logs/phase7-live-verified.log. Evidence: work/phase7-observability-evidence.json.
- Grafana's provisioned dashboard and Explore both rendered without browser page errors; Explore displayed an actual eight-span trace across Relay, inventory and notifications. Screenshots: [dashboard](phase7-grafana.png) and [trace](phase7-trace.png). Logs: work/logs/phase7-grafana-final-browser.log and phase7-explore-browser.log.
- OpenAPI0.7.0 specification, exact packaged contract and live overview/trace-history response schemas passed: work/logs/phase7-contract.log.
- Final runtime: seven services running; all core application/database health checks pass, and monitoring endpoints/data queries pass. Final durable snapshot: 31 events, 62 deliveries, 81 reservations, 4 replay operations, zero active deliveries. One preexisting dead letter was deliberately preserved for investigation. All verification events recovered/delivered. No volumes were deleted.

## Contracts and limits

See [the observability guide](../docs/observability/README.md) for commands, metrics, trace lookup, configuration and troubleshooting. Original body bytes/business headers/receiver keys remain unchanged; only runtime trace transport headers vary per attempt. Legacy rows have null historical context. Trace export is bounded and best effort; it is not a durable audit trail. PostgreSQL retains authoritative counts and history. Counters/histograms reset on process restart; queue gauges refresh every five seconds.

The capacity guard is approximate under concurrent distinct producers; replay of retained work remains available at capacity. Monitoring is local and unauthenticated for convenience, with loopback ports; Grafana's anonymous Editor role enables Explore. No public deployment, log search service, automatic event/inbox purge, ordering guarantee or universal exactly-once guarantee is introduced.

The event operations UI and simulator controls remain phase8. All work is local; no Git operations or publication occurred. Phase8 requires a new user request.
