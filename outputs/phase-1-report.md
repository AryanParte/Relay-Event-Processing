# Relay phase 1 foundation report

Completed November 28, 2026. Scope: roadmap chunk 1, foundation and dependency compatibility. The user deprioritized the interview walkthrough; no presentation script or rehearsal was added.

Relay now builds and runs locally with a live health dashboard, PostgreSQL migrations, and independent inventory and notification service shells. Event intake and delivery processing remain future phases.

## Implemented

- Maven reactor with relay-app, relay-adapter-api, and demo-services; Java 21 enforced and Maven Wrapper distribution checksum pinned.
- Spring Boot application with a system-status API, readiness/liveness, JSON logs, and Prometheus metrics endpoint.
- PostgreSQL foundation migrations with separate non-superuser roles and service-owned schemas.
- Inventory and notification processes exposing actual readiness and role information.
- React/TypeScript dashboard showing live dependency status, manual refresh, loading/error/unknown states, and responsive layout.
- Bounded HTTP probe transport covering full response-body deadlines, response size limits, cancellation, and disabled implicit retries/redirects.
- Four-service Docker Compose runtime, persistent storage, loopback bindings, unprivileged application containers, and pinned multi-architecture image digests.
- Local credential setup, clean build and HTTP smoke scripts; root and deployment documentation.

The adapter module is a framework-independent boundary reserved for the concrete contract. It does not yet contain working adapters. The receiver shells do not yet apply business effects.

## Verified dependency baseline

| Component | Verified version |
| --- | --- |
| Java | 21; local tests on Zulu 21.0.13.1, container runtime Temurin 21.0.13.1 |
| Maven | 3.9.12; wrapper plugin 3.3.4 |
| Spring Boot | 4.2.0 |
| PostgreSQL | 18.7 Alpine |
| Jackson | 3.1.8 |
| CloudEvents Jackson 3 module | 5.1.0 |
| networknt JSON Schema | 3.0.9 |
| Resilience4j | 2.4.0 |
| Micrometer Tracing / OpenTelemetry SDK | 1.8.0 / 1.68.0 |
| Testcontainers | 2.0.5 |
| Node | 24.22.3 |
| React / TypeScript / Vite | 19.3.1 / 7.0.2 / 8.4.0 |
| Playwright | 1.65.1 |

These versions were resolved and compiled, rather than inferred solely from documentation. The application JAR was inspected to confirm the selected libraries and packaged dashboard. Image manifests include Linux amd64 and arm64; runtime execution was verified on this Apple Silicon machine, not separately on amd64.

## Validation evidence

| Check | Result |
| --- | --- |
| Clean source build using scripts/build.sh | Passed: npm clean install, strict TypeScript check, Vite build, Maven clean verify and executable JAR packaging. |
| Backend suite | 9 tests passed, 0 failures/errors/skips. |
| Dependency interoperability | CloudEvents structured JSON round-trip, shared Jackson trees, valid/invalid JSON Schema data, and Resilience4j/Micrometer binding passed together. |
| HTTP transport | Complete body, stalled headers, stalled body, oversized chunked response, interrupted wait, dropped connection without retry, and redirect refusal verified. |
| PostgreSQL integration | Real Testcontainers database; V1 migration, readiness, status API, Prometheus endpoint and independent unhealthy receiver reporting passed. |
| Dashboard browser suite | 4 Playwright tests passed: refresh/changed status, backend failure/recovery, stale health becomes unknown, keyboard navigation and narrow mobile layout. |
| Visual inspection | Desktop and mobile browser screenshots inspected for readability, clipping and overflow. |
| Live production dashboard | Loaded the SPA served by Relay without API mocks; three healthy dependencies, correct version, working real refresh, and zero browser page errors. |
| Docker build and startup | All four services built/started and became healthy; HTTP smoke script passed. |
| Database isolation | All 9 service-role/schema combinations verified: own schema allowed, sibling schemas denied. |
| Receiver outage/recovery | Stopping inventory produced inventory DOWN while notifications and PostgreSQL stayed UP; restored inventory returned to UP. |
| Persistent restart | Compose down/up retained the original platform metadata; each schema still had exactly one successful V1 migration; all services recovered. |

The browser suite uses mocked API responses to exercise deterministic UI states. Actual backend and receiver behavior was verified separately through the running Compose stack and a live production-SPA browser check. The current dashboard is a foundation view, not an implemented event processing dashboard.

![Live Relay foundation dashboard](phase-1-dashboard.png)

Local execution logs are retained under work/logs/, including clean-build.log, maven-verify.log, compose-build.log, compose-smoke.log, and runtime-validation.log. Browser artifacts are under work/dashboard-qa/ and work/dashboard-test-results/. These are scratch evidence, excluded from source packaging.

## Run and verify

From the project root, with Docker running:

```sh
./scripts/setup-local.sh
docker compose --env-file deploy/.env -f deploy/compose.yaml up --build -d --wait
./scripts/smoke.sh
```

Open [Relay at localhost](http://localhost:8080). Inventory and notifications expose information at ports 8081 and 8082; PostgreSQL is on loopback port 15432. The local deploy/.env has already been generated with unique credentials and owner-only permissions. Do not publish it. The setup script preserves existing values.

For a clean source verification with JDK 21, Node 24 and Docker:

```sh
./scripts/build.sh
export PLAYWRIGHT_BROWSERS_PATH="$PWD/work/playwright-browsers"
dashboard/node_modules/.bin/playwright install chromium
npm --prefix dashboard run test:e2e
```

Host defaults were preserved: isolated Java 21, Node 24 and Maven toolchains were downloaded under work/toolchains/ for this session. A future shell needs JDK 21 and Node 24 on its normal paths or must select those local toolchains explicitly. The Docker startup path does not need a host JDK or Node.

Stop only Relay's stack while retaining data:

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml down
```

## Decisions and remaining scope

The phase 1 transport uses the JDK async HTTP client with an explicit deadline around complete bounded body consumption. A request-header timeout alone is insufficient for stalled bodies on this baseline. This transport currently powers readiness probes; delivery tracing, response classification and retry scheduling belong to later phases. Cancellation limits the caller's wait and does not revoke a receiver side effect.

OTel dependencies are aligned and present, but trace export and OTLP metric export are disabled in the foundation runtime. The Prometheus scrape endpoint is available; Prometheus/Grafana/Tempo services and end-to-end delivery traces are not implemented yet.

No event API, durable queue, worker leases, business adapters, receiver idempotency, retries, circuit policy, dead-letter queue, or replay exists yet. Those claims must wait for their own implementation and tests. Phase 2 is canonical intake and atomic fan-out intent.

All work remained local. No Git repository was initialized, no Git write operation ran, and nothing was published or changed in a remote repository.
