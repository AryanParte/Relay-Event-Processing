# Local operations runbook

Run commands from the project root. The [quickstart](../../README.md#run-locally) creates a four-service stack named `relay-local`. Optional monitoring adds three services. All published ports bind to loopback; neither the API nor fault controls provide public-hosting authentication.

## Start, stop and preserve data

```sh
./scripts/setup-local.sh
docker compose --env-file deploy/.env -f deploy/compose.yaml up --build -d --wait
./scripts/smoke.sh
docker compose --env-file deploy/.env -f deploy/compose.yaml ps
```

For monitoring, include both Compose files and the profile on `up` commands:

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml -f deploy/compose.observability.yaml --profile observability up --build -d --wait
```

`restart relay` restarts the existing container and preserves its configuration. `up` can recreate containers: using only the base file disables application trace export. A receiver restart resets its fault mode/counters; inboxes/effects persist. Relay restart resets local circuits/counters, while attempts, budgets, schedules, history and replay receipts persist.

To stop the entire optional stack while preserving all volumes:

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml -f deploy/compose.observability.yaml --profile observability down
```

For a core-only installation, omit the overlay/profile. PostgreSQL initialization runs only on an empty volume. Editing passwords in `deploy/.env` does not change existing database-role passwords. Keep the environment file private; do not print expanded Compose configuration into shared reports.

## Investigate a delivery

1. Find the producer ID/source in **Events**. Inspect each destination; one successful sibling does not mean the whole event succeeded.
2. Open delivery detail. Check status, cycle, next eligible time, remaining budget/deadline and last HTTP/outcome category.
3. Read attempts and lifecycle history. `UNKNOWN` means Relay lacks a reliable acknowledgement; the receiver may already have committed. `LEASE_EXPIRED` follows ownership loss. A circuit deferral is distinct from a dispatched attempt.
4. Check **Overview** destination circuit/capacity and **Local controls** mode. Receiver readiness can be healthy while its business endpoint intentionally fails. `/api/v1/system` probes dependencies separately; Relay readiness checks its database, not downstream availability.
5. Correlate the delivery/attempt/trace ID in application logs or Grafana Explore. A missing trace can result from sampling or best-effort export loss; database history remains authoritative.

```sh
curl -fsS http://localhost:8080/api/v1/overview
curl -fsS http://localhost:8080/api/v1/destinations
curl -fsS 'http://localhost:8080/api/v1/deliveries?status=DEAD_LETTER&limit=20'
docker compose --env-file deploy/.env -f deploy/compose.yaml logs --tail=100 --no-log-prefix relay inventory notifications
```

History has independent attempt/transition/replay offsets. Follow `hasMore` fields instead of assuming a first page is the entire history. Live offset pages can shift during concurrent changes.

## Recover failed work

Restore the receiver or fix its historical configuration, then replay **only the failed destination** from Dead letters. The API equivalent requires a delivery UUID, its current expected cycle, and a new command UUID:

```sh
curl -i -X POST http://localhost:8080/api/v1/deliveries/DELIVERY_UUID/replays \
  -H 'Content-Type: application/json' \
  --data '{"requestId":"COMMAND_UUID","expectedCycle":1}'
```

Replace the placeholders. New acceptance returns `202`; repeating the exact command returns `200` with its original receipt, including after successful delivery. Save that command before sending. Retry an uncertain response with the same command, not a new UUID. New commands against active/delivered work or the wrong cycle return `409`; refresh current state. Acceptance starts asynchronous work and is not delivery success.

Replay retains request bytes, preparation versions and the receiver key, and leaves successful siblings untouched. It does not edit payloads or fix missing historical adapters. Such configuration failures will return to dead letter until corrected. [Replay details](../reliability/replay.md).

## Common symptoms

| Symptom | Check / action |
| --- | --- |
| Port already allocated | Change the relevant ports in `deploy/.env`; pass matching URL overrides to smoke checks. A frontend dev proxy still targets 8080 unless configured. |
| PostgreSQL authentication failure after editing `.env` | The volume retains old role credentials. Restore the matching configuration or deliberately administer the role; restarting will not reinitialize it. |
| Build rejects Java or Node | Use JDK 21 and Node 24, or the Docker build. Host Java 23 / Node 20 are outside the tested build contract. |
| Testcontainers cannot connect | Start Docker, verify `docker info`, and ensure the test process can reach its daemon. Tests intentionally fail if PostgreSQL cannot start. |
| `503 CAPACITY_EXCEEDED` | Inspect active backlog and receiver health. Drain/recover work; retry producer requests with the same identity. The guard is approximate under concurrency. |
| Delivery stays pending/retry-wait | Check worker enabled state, due time, destination capacity and circuit; plain JVM dispatch defaults off. An open circuit defers, and a future schedule survives restart. |
| Unknown timeout but visible receiver effect | Expected ambiguity: retry/recovery reuses the key and obtains the committed result. Do not generate a replacement event merely because an acknowledgement was lost. |
| No Grafana trace | Include the overlay, check Tempo readiness and sampling/export settings, then search a new attempt's trace ID. Old/missing spans are not reconstructed. |
| UI shows stale values / disables replay | Restore API connectivity and wait for a fresh read. Inspect the API directly if needed. Do not interpret failed reads as an empty queue. |
| UI retains a saved command | Retry that exact command after an uncertain response. Browser storage is per origin/profile; do not coordinate concurrent operators through it. |

## Reset and retention

There is no automatic purge. Events, attempts, replay receipts and receiver inbox/effect records accumulate. Keep them for as long as replay/deduplication is required. Normal `down` preserves all of them. Monitor Docker disk use and `/api/v1/overview`; process counters and sampled metrics are not the authoritative retained-record totals.

For an **intentional complete local reset**, stop sending events and close active dashboard tabs, then run the following only when all Relay and receiver data can be discarded:

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml -f deploy/compose.observability.yaml --profile observability down --volumes
```

This deletes the named PostgreSQL, Prometheus and Tempo volumes for this Compose project. It destroys accepted work, receiver deduplication and monitoring history. It does not delete `deploy/.env`. Clear saved Relay commands in browser storage before using a fresh database, then rerun the quickstart. Old identities can be accepted as new after reset, and old keys no longer prevent repeated effects. Do not reset just one receiver schema while retaining replayable Relay work.

The MVP has no managed backup/restore procedure. The isolated phase 10 verification exercised stop/start persistence and complete reset on its own temporary volumes; the existing development data was preserved. [Verification report](../../outputs/phase-10-report.md).
