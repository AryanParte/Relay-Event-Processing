# Building, testing and maintenance

## Prerequisites and the normal check

Use JDK 21, Node 24, Docker with Compose v2, curl and OpenSSL. Python 3.11+ is needed only for the live fault/workload scripts. Maven 3.9.12 is supplied by the committed wrapper. Java dependencies follow the pinned Spring Boot 4.2.0 parent plus explicit overrides; frontend dependencies use `dashboard/package-lock.json`; Docker images use immutable digests.

From the root:

```sh
./scripts/build.sh
dashboard/node_modules/.bin/playwright install chromium
npm --prefix dashboard run test:e2e
```

On Linux, install browser OS dependencies with `dashboard/node_modules/.bin/playwright install --with-deps chromium`. The build runs `npm ci`, type checking, Vite production build, then Maven `clean verify`. Maven packages `dashboard/dist` and the OpenAPI document into the application. Docker image builds skip test execution and therefore do not replace this check.

Useful narrower commands:

```sh
./mvnw --batch-mode --no-transfer-progress verify
./mvnw --batch-mode --no-transfer-progress -pl examples/adapter-example -am test
npm --prefix dashboard run typecheck
npm --prefix dashboard run dev
```

A backend-only build may package a missing or stale UI; run the root build when distributing a JAR. Vite development serves on 5173 and proxies API calls to Relay on 8080. Tests start their own Vite instance on 4175 and fail if the port is occupied.

## What each layer proves

| Layer | Checks and limits |
| --- | --- |
| Java unit/contract tests | Schema/preparation, response classification, deadlines, injected retry policy and the independent adapter interface. |
| PostgreSQL integration tests | Atomic intake/fan-out, concurrent deduplication, lease ownership/fencing, durable schedules, replay races/rollback, metrics/history and real receiver inbox/effect transactions. Testcontainers starts isolated databases. |
| Toxiproxy integration tests | Latency and disconnection through a TCP proxy with a PostgreSQL ledger; an in-memory HTTP receiver isolates worker/network behavior. Receiver transaction tests cover the separate effect boundary. |
| Playwright | Navigation/search/pagination, runtime response guards, stale/errors, saved-command retry, modes, keyboard/mobile layout. API responses are intercepted; this suite does not prove live delivery. |
| Packaged smoke | All application readiness endpoints, dependency status, receiver identity endpoints and SPA root served by the actual Docker build. |
| Live fault verification | Pre/post-commit timeouts, receiver restart deduplication, 503 exhaustion/replay, healthy sibling progress and SIGKILL recovery with real retained effects. |
| Bounded workload | Intake/delivery latency at a stated offered rate, ledger/effect reconciliation, sampled queue/pool behavior and query plans. Not a saturation or soak test. |

Backend reports are under each module's `target/surefire-reports/`. Browser failure screenshots/traces are under `work/dashboard-test-results/`. Tests use real containers; do not disable them to make a failed Docker configuration appear green.

## Live checks

Start the stack using the root README. Run fault checks and benchmarks sequentially, with no existing active deliveries. They retain synthetic events for investigation and use the current `deploy/.env` ports. The fault script restarts only Relay's containers, restores healthy receiver modes and never deletes volumes.

```sh
./scripts/smoke.sh
python3 scripts/verify-phase9-faults.py
python3 scripts/benchmark-local.py
```

See [fault/workload instructions](reliability/fault-verification.md) for detailed prerequisites and the [measured baseline](../outputs/phase-9-performance.md) for conditions. Historical phase scripts are retained for targeted regressions; they may change service state. Do not run several against the same stack at once. Optional observability verification is documented [separately](observability/README.md#verification).

## CI

[Verify Relay](../.github/workflows/ci.yml) runs on pull requests to `main`, pushes to `main`, or manual dispatch. It uses Ubuntu 24.04, JDK 21 and Node 24.22.3. Actions are pinned to upstream commit SHAs; the Java 21 patch is resolved by setup-java. The runner image itself is maintained by GitHub, so this is not a fully hermetic build.

The job runs the normal clean build with PostgreSQL/Toxiproxy, installs Chromium plus Linux dependencies, runs browser checks, validates both Compose configurations, builds/starts the core packaged stack, and runs smoke checks. Cleanup deletes only the disposable CI runner's Compose volumes. Reports and browser failure evidence are retained for seven days; generated `.env` credentials are not uploaded. No repository secrets, deployment or publication step is required.

The live SIGKILL script, 1,000-event workload and optional monitoring are intentionally not rerun on every PR; their evidence and repeatable commands are checked in. Workflow setup follows [GitHub's Maven guidance](https://docs.github.com/en/actions/tutorials/build-and-test-code/java-with-maven) and [Playwright's CI guidance](https://playwright.dev/docs/ci-intro). Local results and actual remote CI results must be reported separately.

## Maintenance

Keep dependency changes small. Change the Maven parent/explicit properties, npm manifests plus lockfile, or image tag **and digest** together; run the affected verification and record version/platform evidence. A reproducible pin is not a promise that a version remains current or free of vulnerabilities. Do not silently update only documentation version labels.

Add Flyway migrations instead of editing already-applied migrations. For receiver contract changes, retain old adapter versions and stable request interpretation while historical deliveries can be replayed. Changing a destination address must preserve the logical receiver and its deduplication records. [Adapter extension checklist](adapters/README.md).

Keep credentials, caches, toolchains, raw evidence and generated output ignored. `work/` is local scratch; `outputs/` holds deliberate reports. No project license has been selected. Future Kafka/other-protocol ingress, producer outbox, retention, multi-instance qualification or cloud deployment require their own scope and verification.
