# Local runtime

The local topology contains Relay, PostgreSQL and two independent simulator processes. Inventory and notifications reuse one image but have different configured roles, database users and schemas. Relay durably accepts event/delivery intent and exposes delivery, history, replay and overview APIs. The receivers expose health, business endpoints and effect inspection with transactional idempotency. Compose enables bounded leased dispatch, retries and recovery after initial receiver startup. Interactive simulator controls are enabled locally: HEALTHY, UNAVAILABLE, TIMEOUT_BEFORE_COMMIT and COMMIT_THEN_TIMEOUT. See [fault verification](../docs/reliability/fault-verification.md) for behavior, controls and measured-workload commands.

From the project root, run the setup script to generate unique local credentials without replacing an existing environment file. Then start the stack:

```sh
./scripts/setup-local.sh
docker compose --env-file deploy/.env -f deploy/compose.yaml up --build -d --wait
```

The dashboard is at `http://localhost:8080`. Simulator information is at `http://localhost:8081/api/v1/info` and `http://localhost:8082/api/v1/info`. All three services expose `/actuator/health/readiness` and `/actuator/health/liveness`. Readiness includes a database check; liveness does not. PostgreSQL is available on loopback port 15432 for development tools. Port overrides belong in `deploy/.env`.

```sh
docker compose --env-file deploy/.env -f deploy/compose.yaml down
```

Stopping the stack preserves the database volume. Initialization scripts run only for an empty volume; editing a password in the environment file does not change an existing database role's password. No automated volume deletion is part of the startup or shutdown path.

Each application connects with its own non-superuser role and migrates only its schema. Neither simulator can access the other simulator's or Relay's tables. The shared PostgreSQL server is a common failure domain, not cross-service transaction coordination.

## Pinned image sources

The Docker Hub registry returned manifests for the following exact tags and multi-platform digest indexes on November 28, 2026. Each includes Linux amd64 and arm64. Dockerfile and Compose hold the immutable digests.

| Use | Image tag |
| --- | --- |
| Database | `postgres:18.7-alpine3.24` |
| Java runtime | `eclipse-temurin:21.0.13.1_2-jre-alpine-3.24` |
| Java build | `maven:3.9.12-eclipse-temurin-21-alpine` |
| Frontend build | `node:24.22.3-alpine3.24` |

The PostgreSQL 18 volume mounts `/var/lib/postgresql` as required by the official image's versioned data directory layout. Applications run as an unprivileged user. The Java runtime's Alpine tools provide the health probe; no extra operating-system packages are installed. [PostgreSQL official image](https://hub.docker.com/_/postgres)

Image tags and architecture availability were verified against the registry; successful execution is recorded separately in the project state. A pin provides reproducibility and must be deliberately refreshed for future updates.

## Optional observability

Use deploy/compose.observability.yaml with the base Compose file and --profile observability to add pinned Prometheus, Grafana and monolithic Tempo. The overlay enables asynchronous OTLP export on all three applications without making monitoring a startup dependency. See [operations guide](../docs/observability/README.md) for exact commands, ports, readiness checks, dashboard/trace lookup, resource limits and core-only shutdown. Application JSON logs rotate at10MB with three files.
