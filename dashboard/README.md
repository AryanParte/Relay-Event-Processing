# Relay operational dashboard

The production React/TypeScript SPA is served by Relay at [localhost:8080](http://localhost:8080). Five views use the live engine: Overview, Events, Deliveries, Dead letters, and Local controls. No delivery state or counters are fabricated in the application.

Overview combines a durable PostgreSQL snapshot with process-local circuit/capacity counters. Dependency readiness is a separate manual check: a healthy receiver can intentionally return HTTP503 for business requests. The UI labels these separately. Event search matches a literal, case-insensitive substring of source, producer ID or receipt UUID and can filter aggregate status. Delivery filters and independent attempt/history/replay pagination support investigation. Delivery details show the immutable outbound request, versions, stable key, cycle budget/deadline, next eligible time, last outcome and trace references.

Operational reads poll two seconds after the previous request completes. There is no overlap within a view's resource poll, and navigation cancels obsolete requests. Reads have ten-second browser deadlines. Failed reads retain a labeled last successful snapshot; new replay eligibility is disabled until current state returns. Offset pages are live views, not stable snapshots across requests. Trace IDs can be copied into the optional Grafana Explore view described in the [observability guide](../docs/observability/README.md).

## Local failure controls

The sample-order action submits one canonical order through the ordinary event API. Receiver controls set HEALTHY, UNAVAILABLE, TIMEOUT_BEFORE_COMMIT or COMMIT_THEN_TIMEOUT through Relay's fixed inventory/notifications allowlist. UNAVAILABLE returns HTTP503 before the receiver inbox/effect transaction. It affects every delivery to that receiver; it never changes Relay ledger rows directly. TIMEOUT_BEFORE_COMMIT waits3s then returns503 without an effect. COMMIT_THEN_TIMEOUT commits a new effect and delays its response3s, while duplicates promptly return their stored result. Restore healthy when finished. Existing dead letters require explicit per-delivery replay. See [fault verification](../docs/reliability/fault-verification.md) for precise semantics and checks.

`relay.demo.controls-enabled` defaults to false in Relay and the receivers. The supplied local Compose file explicitly sets `RELAY_DEMO_CONTROLS_ENABLED=true` for all three applications. These unauthenticated controls are for trusted local development; keep the supplied loopback bindings. Modes and request counters reset on receiver restart, while receiver inbox records/effects persist. Counters include valid business requests and count rejected requests separately from committed effects. Requests admitted before a mode change may still finish.

Pending order bodies and replay request IDs/expected cycles are saved in this browser's localStorage **before** submission. A lost response offers “Retry saved order/replay,” including after reload. Replays reuse the original request ID even if the delivery has already succeeded. Definitive replay conflicts refresh current eligibility. Storage-write failure prevents sending an operation. This is single-operator convenience, not a distributed browser command queue: clearing browser data, changing origins/profiles, or simultaneous tabs can lose coordination. The API remains authoritative. A replay receipt means accepted for asynchronous processing, not successfully delivered.

## Development and checks

Use Node 24. From the project root:

```sh
npm --prefix dashboard ci
npm --prefix dashboard run dev
npm --prefix dashboard run build
```

Vite binds to [127.0.0.1:5173](http://127.0.0.1:5173) and proxies `/api` to Relay on port8080. A running backend is required for actual operational data. Docker/root Maven packaging includes `dashboard/dist` in the application.

```sh
export PLAYWRIGHT_BROWSERS_PATH="$PWD/work/playwright-browsers"
dashboard/node_modules/.bin/playwright install chromium
npm --prefix dashboard run test:e2e
node scripts/verify-phase8-dashboard.mjs
```

The first command suite starts/stops its own Vite server on4175 and uses contract-shaped intercepted API responses. It checks search/navigation/pagination, stale/error handling, malformed responses, saved-command retry across reload, controls, keyboard navigation and mobile overflow. The separate live script requires the running local Compose stack on8080/8081/8082. It triggers real inventory503 responses, submits an order from the UI, waits for dead letter, restores inventory, replays, and verifies immutable request identity, unchanged notification history and one effect in each receiver. It restores both receivers to HEALTHY in cleanup and leaves the recovered event for inspection. Evidence/logs go in work/; representative screenshots go in outputs/. No interview rehearsal is required.
