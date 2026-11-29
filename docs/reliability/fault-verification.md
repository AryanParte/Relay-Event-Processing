# Fault verification and local workload

Relay's local receiver modes produce actual responses, timeouts and persisted business effects. They do not assign delivery status. The worker observes these outcomes through its ordinary adapter, retry, circuit, lease and replay code. Controls default off; the supplied loopback-bound Compose stack explicitly enables them.

## Receiver modes

| Mode | Behavior | Meaning for Relay |
| --- | --- | --- |
| HEALTHY | Validate, atomically persist or deduplicate, return 200. | Acknowledgement follows the receiver transaction. |
| UNAVAILABLE | Return 503 before the transaction. | Retryable rejection; no effect for that request. |
| TIMEOUT_BEFORE_COMMIT | Wait 3s, then return 503 without entering the transaction. | The 2s Relay deadline expires first, so Relay records UNKNOWN. The fixture knows it did not commit; an arbitrary receiver need not provide that certainty. |
| COMMIT_THEN_TIMEOUT | Commit a new inbox/effect, then delay its response 3s. An existing identical key returns its stored result promptly. | First attempt has an ambiguous timeout; retry resolves to the already committed result without another effect. |

The mode is captured when a valid request enters; a later mode change does not change that request. Request counters include valid requests; rejected requests include 503 and pre-commit timeout requests, with the latter counted when selected. Delays are fixed and bounded, occur outside database transactions, and occupy a receiver HTTP request thread. The simulator is intended for small local fault workloads, not uncontrolled high-rate fault injection. Readiness can remain UP while business requests fail.

The transaction's INSERT winner flag selects the delayed response after commit. There is no unbounded in-memory key tracker, no reset of deduplication data, and no new migration. Concurrent identical requests have one transaction winner. Existing keys remain duplicates after receiver restart and after changing modes. A changed payload under the same key still conflicts. Modes/counters reset to HEALTHY/zero on restart; committed inboxes/effects persist. A delayed response is an acknowledgement timeout, not an assertion that TCP bytes are permanently lost.

Use Local controls in the dashboard or:

```sh
curl -X PUT 'http://localhost:8080/api/v1/demo/destinations/inventory/mode?value=COMMIT_THEN_TIMEOUT'
curl -X PUT 'http://localhost:8080/api/v1/demo/destinations/inventory/mode?value=HEALTHY'
```

Restore HEALTHY when finished. Restoring a receiver does not replay terminal dead letters. Replay only the affected destination through its detail page or the replay API.

## Automated fault checks

Run the ordinary build to include the receiver and Toxiproxy integration tests:

```sh
./scripts/build.sh
npm --prefix dashboard run test:e2e
python3 scripts/verify-phase9-faults.py
```

Build with JDK 21 and Node 24; Docker must be available for Testcontainers. The live script requires the built, running local Compose stack and no existing active deliveries. It reads local port configuration from deploy/.env, without printing credentials. It leaves synthetic records for inspection and restores receivers to HEALTHY. It restarts existing containers without recreating them, retaining optional telemetry configuration. It does not remove volumes or edit Relay ledger state. Run fault and workload scripts sequentially; they operate on the same local receivers.

The live check verifies healthy delivery, a pre-commit timeout and healthy sibling progress, a post-commit timeout followed by prompt duplicate resolution, receiver restart deduplication, four 503 dead letters and guarded replay, and SIGKILL of Relay with pending and in-flight work after a real receiver commit. Restart must reclaim the lease, retain an UNKNOWN attempt and finish with one effect per receiver. Cleanup starts Relay even if a check fails. Failed checks leave evidence in the ledger; they do not discard or reset it.

The Testcontainers network test routes inventory TCP traffic through digest-pinned Toxiproxy 2.12.0 while notifications bypass it. Downstream latency delays acknowledgement after the HTTP test receiver records its result; disabling the proxy disconnects inventory. Both produce UNKNOWN attempts and recover after fault removal. This test uses a small in-memory HTTP receiver to isolate network/worker behavior plus a real PostgreSQL delivery ledger. The separate receiver integration tests and live script prove actual receiver transaction semantics. A network test does not replace a commit-boundary test.

Sources for the chosen test integration and fault directions: [Testcontainers Toxiproxy module](https://java.testcontainers.org/modules/toxiproxy/), [Shopify Toxiproxy toxics](https://github.com/Shopify/toxiproxy#toxics). The module follows the project's Testcontainers 2.0.5 BOM and is test-scoped; Toxiproxy is not added to the normal runtime.

## Bounded workload

```sh
python3 scripts/benchmark-local.py
# Smaller functional measurement, or a deliberately higher offered rate:
python3 scripts/benchmark-local.py --events 100 --rate 5 --concurrency 8
```

Defaults are 1,000 unique small events at 5 offered events/s, with at most 8 intake requests in flight and 180s to drain after intake. The script requires both receivers HEALTHY and no preexisting active work. It creates a unique source to distinguish this run from existing records. It opens a fresh HTTP connection for each intake, performs no producer retry, bounds its client queue and reports scheduling lag when the client cannot keep the offered rate. There is no warmup exclusion or benchmark-only server tuning. The existing worker, schema validation, logging and optional telemetry remain in use.

Acceptance latency measures client request start to receipt with a monotonic clock. Delivery latency uses persisted server acceptance time to the final acknowledged attempt; event completion is the later of its two acknowledgements. Percentiles use nearest-rank calculation. Request/acceptance timings and server-side delivery timings have different endpoints and should not be subtracted to infer service time. Throughput includes the offered interval and final drain, so this workload measures behavior at a stated load, not maximum capacity.

The evidence records host/Docker resources, versions, payload bytes, request concurrency, offered/observed rate, accepted/rejected requests, queue samples, connection-pool samples, durable counts, per-delivery timings and read-only EXPLAIN ANALYZE plans. Queue/pool peaks are one-second samples, not continuous maxima. Every accepted event must have two ledger rows, and every row is accounted for by state. A clean baseline also requires all 2,000 deliveries acknowledged and exactly 1,000 effects in each receiver. Uncertain acceptance remains discoverable by the run's source and makes the check fail rather than being silently excluded.

Raw evidence is kept under work/phase9-fault-evidence.json and work/phase9-benchmark-evidence.json. Published summaries are in [phase9 report](../../outputs/phase-9-report.md) and [performance report](../../outputs/phase-9-performance.md). Existing workloads and retained data affect measurements; keep those conditions visible. No universal exactly-once, loss-free storage, ordering or maximum-throughput guarantee follows from these checks.
