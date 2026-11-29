# Phase 9 — measured local baseline

Measured November 28, 2026 against the local Docker Compose stack. This is one bounded run at a stated offered load, with no performance tuning or production capacity claim.

## Workload and accounting

Command: `python3 scripts/benchmark-local.py` — 1,000 unique small order events at 5 offered events/s, at most 8 concurrent intake requests, 180-second maximum drain. Each event fans out to inventory and notifications. Unique source: `urn:relay:benchmark:89c35089-d2a6-44fc-882d-adbd620a8425`.

| Measure | Result |
| --- | ---: |
| Intake acknowledged / ledger events | 1,000 / 1,000 |
| Ledger deliveries / delivered | 2,000 / 2,000 |
| Pending, in flight, retry wait, dead letters for this run | 0 each |
| Inventory effects / notification effects | 1,000 / 1,000 |
| Durable attempt reservations | 2,000 |
| Offered event rate | 5.00/s |
| Observed accepted event rate | 5.00/s |
| Delivered rate across offering and drain | 9.99/s |
| Intake duration | 199.83 s |
| Accounted run duration, including drain/check | 200.23 s |
| Payload size | 402 bytes |
| Maximum client scheduling lag | 50.47 ms |
| Maximum sampled active deliveries | 9 |
| Maximum sampled oldest-active age | 1.62 s |

Every acknowledged event was found in the durable ledger with exactly two destination rows. All 2,000 rows reached DELIVERED. Each participating receiver had 1,000 effects keyed to those rows. No producer retry was used. Existing records were retained and excluded by source; the one preexisting dead letter is not a workload failure.

## Latency

Nearest-rank percentiles over successful requests or completed work, with no excluded warmup subset:

| Interval | p50 | p95 |
| --- | ---: | ---: |
| Client intake request to receipt | 9.68 ms | 44.25 ms |
| Persisted acceptance to individual destination acknowledgement | 152.56 ms | 286.60 ms |
| Persisted acceptance to both destination acknowledgements | 153.48 ms | 293.47 ms |

Client timings use a monotonic clock and a fresh HTTP connection per request. Delivery/event timings use PostgreSQL acceptance and final acknowledged-attempt timestamps. They are different intervals, not interchangeable latency estimates. The server had already processed the phase9 fault checks before this run. Queue and pool peaks below are sampled once per second and may miss brief peaks.

## Environment

- Host: Apple M3; arm64; 8 logical CPUs; 16 GiB memory.
- OS: macOS-26.6.2-arm64-arm-64bit.
- Docker: "29.6.2" CPUs=8 Memory=8321798144 OS=Docker Desktop Architecture=aarch64.
- 16 containers were running on the shared Docker host. The seven-service Relay stack included Prometheus, Grafana and Tempo, with tracing enabled. No host-isolation claim is made.
- Runtime: Java Temurin 21.0.13.1+2 (verified with `java --version` in the running Relay container); Spring Boot 4.2.0; PostgreSQL 18.7; application 0.1.0-SNAPSHOT. Images are digest-pinned in Dockerfile and Compose.
- Defaults retained: 250 ms polling; 2 concurrent tasks per destination; 2 s HTTP deadline; 5 attempts/10-minute cycle; Relay database pool of 8 and receiver pools of 4 each. No benchmark-specific worker/database setting was changed.

## Pool and query-plan observations

Relay's sampled active connections peaked at 4.0, pending borrowers at 0.0. Its cumulative connection-timeout counter was 0.0 at the first sample and 0.0 at the last. The raw evidence includes final pool acquisition counters and samples. No sustained pool saturation was observed at this offered load.

Read-only EXPLAIN ANALYZE/BUFFERS results after drain:

| Access path | Observed index/access | Execution time |
| --- | --- | ---: |
| producerLookup | events_producer_identity | 0.155 ms |
| dueWork | delivery_status_search | 0.119 ms |
| attemptHistory | delivery_attempts_delivery_id_cycle_ordinal_key | 0.093 ms |

These plans verify selective access at this retained-data size, not at enterprise scale. The due-work query was measured after drain, with no due rows; it does not measure claim locking or contention under backlog. Query timings are individual warm-cache observations, not benchmark percentiles. Event substring search was not included in this workload.

No demonstrated bottleneck at five offered events/s justified changing worker semantics, pool sizes or indexes. The existing scheduler launches at most two tasks per destination per 250 ms tick, implying a nominal polling ceiling near eight events/s for a two-destination order before other costs. That is an inference from the scheduler, not measured saturation capacity. Higher rates, larger payloads, longer retention, contention and additional destinations need separate measurements before tuning.

## Reproduce and inspect

See [fault/workload guide](../docs/reliability/fault-verification.md) and [workload source](../scripts/benchmark-local.py). [Compact machine-readable measurements](phase-9-measurements.json) are committed with this report. Raw request timings, per-delivery timings, one-second samples, exact counters and query plans are retained locally in work/phase9-benchmark-evidence.json; the console summary is in work/logs/phase9-benchmark.log. Running the command again retains another source and more ledger/effect rows. No records are purged by verification.
