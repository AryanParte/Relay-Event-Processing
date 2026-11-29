# Relay research and technology decisions

Research date: November 28, 2026. Primary project documentation and specifications inform the planning findings below. Subsequent phase 1 dependency compatibility and runtime verification are recorded in [the phase 1 report](../phase-1-report.md). No delivery-performance measurements exist yet.

Relay is a strong complement to Nexus if it concentrates on runtime delivery and recovery. Nexus addresses API lifecycle and backward compatibility. Relay should demonstrate what happens after an event is accepted: durable intent, partial failure, retries, ambiguous outcomes, investigation, and safe operator recovery. A complete failure demonstration is more valuable here than a long list of infrastructure products.

## What existing integration platforms teach us

| Platform | Relevant findings | Decision for Relay |
| --- | --- | --- |
| Oracle Integration | Separates adapters from configured connections; failed instances and resubmission have explicit operational behavior and eligibility. | Borrow adapter/connection separation, mappings, activity history, and scoped recovery. Do not reproduce its designer or managed platform. |
| Apache Camel | Embeddable enterprise integration patterns, routing DSLs, and many transport components; existing redelivery and dead-letter handlers. | Strong option for protocol breadth. Defer for two HTTP destinations, where Relay still needs a durable delivery ledger. |
| Spring Integration | Spring-native endpoints, routing, transformations, and persistent message-store options. | Credible alternative to custom dispatch infrastructure. Defer because the channel lifecycle would need reconciliation with Relay's delivery lifecycle. |
| Kafka Connect | Source/sink connector contracts, worker execution, configuration and offsets around Kafka. | Borrow the connector/configuration boundary. Defer runtime use; Relay's initial focus is individual HTTP delivery recovery. |

Oracle's connection model and resubmission documentation support these boundaries; resubmission is not a blanket promise that arbitrary operations are safe to repeat. Relay should expose which destination is replayed and retain its previous outcomes. [Oracle connections](https://docs.oracle.com/en/cloud/paas/application-integration/integrations-user/connections.html), [Oracle resubmission](https://docs.oracle.com/en/cloud/paas/application-integration/integrations-user/resubmit-failed-messages.html)

Camel would be appropriate if SOAP, JMS, SFTP, or a large connector catalog became central. Its in-memory SEDA component cannot be the durable acceptance boundary. Its error handler can already retry; adding it later requires one explicit owner of the retry policy. Camel is not rejected as incapable—its breadth is beyond this MVP's needs. [Camel overview](https://camel.apache.org/manual/faq/what-is-camel.html), [SEDA durability limit](https://camel.apache.org/components/4.22.x/seda-component.html), [dead-letter handling](https://camel.apache.org/components/4.22.x/eips/dead-letter-channel.html)

Spring Integration offers JDBC stores, so “Spring messaging is in-memory only” would be incorrect. It could reduce custom queue mechanics, but would not remove the need for Relay's destination history and replay contract. [Spring Integration overview](https://docs.spring.io/spring-integration/reference/overview.html), [message stores](https://docs.spring.io/spring-integration/reference/message-store.html)

Kafka Connect is best aligned with moving data into and out of Kafka. Its delivery guarantees depend on connector and destination behavior; they do not make generic HTTP mutations exactly once. [Connect overview](https://kafka.apache.org/44/kafka-connect/overview/), [Connect guarantees](https://kafka.apache.org/44/kafka-connect/user-guide/)

## Durable processing options

| Option | Advantages for Relay | Cost or limitation | Verdict |
| --- | --- | --- | --- |
| PostgreSQL delivery ledger and work table | One acceptance transaction, per-target due times, direct inspection and replay, one durability store. | Relay must implement claims, leases, stale-worker guards and recovery; polling and table growth limit scale. | Recommended. |
| Kafka plus delivery database | Retained stream, partition ordering, independent consumer groups, recognizable streaming platform. | Extra DB/broker boundary; delayed HTTP retries and history still need design; retries complicate ordering. | Defer to an extension. |
| RabbitMQ plus delivery database | Natural work queues, routing, acknowledgements, publisher confirms. | Extra boundary and retry/DLQ topology; acknowledgements do not make HTTP effects atomic. | Best broker alternative if queued transport becomes a requirement. |
| Only an in-memory executor | Very small prototype. | Accepted work can vanish on process failure. | Reject as the durable queue. |

PostgreSQL explicitly supports queue-like consumers with SKIP LOCKED. This justifies using its concurrency primitives, not claiming it is a stream broker. [PostgreSQL locking clause](https://www.postgresql.org/docs/18/sql-select.html)

Kafka transactions coordinate Kafka records and offsets; external-system effects require cooperation. A database/broker design would need a transactional outbox for accepted work publication, and idempotent consumers for redelivery. Debezium's outbox router is a credible later component. The proposed database-only intake avoids that particular dual write, while the producer's own database-to-Relay boundary remains outside scope. [Kafka semantics](https://kafka.apache.org/44/design/design/), [Debezium outbox router](https://debezium.io/documentation/reference/transformations/outbox-event-router.html)

RabbitMQ separates publisher confirms from consumer acknowledgements and documents redelivery. Its dead-letter safety also depends on configuration; default republishing and quorum at-least-once dead-lettering differ. It is a valid alternative, not a shortcut around reliability design. [RabbitMQ reliability](https://www.rabbitmq.com/docs/reliability), [dead-letter exchanges](https://www.rabbitmq.com/docs/dlx)

## Existing durable schedulers and workflow tools

| Tool | What we can reuse | Why it is not selected initially |
| --- | --- | --- |
| db-scheduler | Embedded SQL-backed scheduled tasks, polling, heartbeats, dead-execution handling. | Good fallback if custom claiming becomes too costly. Integration would need proof of atomic scheduling and agreement between job and delivery state. |
| JobRunr | Database-backed background jobs, retries, inspection dashboard. | Can accelerate generic job processing, but method/job identity is not Relay's immutable event/destination contract. Avoid a second recovery UI and competing retry policy. |
| Spring Modulith event publication registry | Transactional publication records, incomplete-event recovery, lifecycle support. | Optimized around application-module listeners. Relay needs independently addressed external delivery records and operator replay. |
| Temporal | Durable execution, activity scheduling, failure handling and workflow history. | Excellent for long-running workflows and sagas; additional runtime/model is unnecessary for independent HTTP fan-out. Activities still need idempotency. |

These are serious reuse options. Custom scheduling is justified only because it is small, central to the learning objective, and exposes one inspectable delivery state. It is not generally safer than mature schedulers. Chunk 4 is a go/no-go checkpoint: if ownership and crash recovery cannot be expressed and tested simply, reconsider db-scheduler before building more UI. [db-scheduler](https://github.com/kagkarlsson/db-scheduler), [JobRunr](https://www.jobrunr.io/en/documentation/), [Spring Modulith events](https://docs.spring.io/spring-modulith/reference/events.html), [Temporal activities](https://docs.temporal.io/activities)

## Recommended stack and compatibility

| Layer | Recommendation | Reason and implementation gate |
| --- | --- | --- |
| Language | Java 21 LTS | Demonstrates JVM backend engineering; sufficient for the proposed workload. Java 25 adds no required MVP behavior. |
| App framework | Supported Spring Boot 4.x, Spring MVC | Familiar enterprise model, HTTP/API infrastructure and observability. Start compatibility checks with 4.2.0; consider a supported 4.1 patch only for a verified blocker. |
| Build | Maven Wrapper and BOM-managed dependencies | Reproducible local build with deliberate version alignment. |
| Persistence | PostgreSQL 18, JDBC, Flyway | Explicit transactions, constraints and queue SQL; pin a current 18.x patch/image digest at implementation. |
| HTTP | Spring RestClient with an explicitly configured underlying client | One synchronous request per dispatch, bounded pools, real connection and total deadlines, tracing-aware builder. |
| Resilience | Resilience4j core circuit breaker and bulkhead APIs | Reuse breaker state machine and isolation; Relay's persisted due times own retries. |
| Envelope/schema | CloudEvents Java SDK, JSON Schema 2020-12, networknt validator | Standard identity/envelope and established payload validation. Support structured JSON only. |
| Transformation | Small deterministic Java functions | Versionable and testable; no mapper DSL or arbitrary scripts. |
| Operations UI | React, TypeScript, Vite; Node 24 LTS build tooling | Client-only dashboard served by Relay; no SSR or separate UI backend. |
| Telemetry | Actuator/Micrometer, OpenTelemetry OTLP, Prometheus, Grafana, Tempo | Reuse instrumentation/export/storage; custom UI remains responsible for event investigation and replay. |
| Local runtime | Docker Compose | Four core containers; optional telemetry/fault profiles. No paid cloud dependency. |
| Verification | JUnit, Testcontainers PostgreSQL, HTTP fixtures, Toxiproxy, a few Playwright flows | Exercise real transactions and faults rather than relying on mocks. |

The official Boot requirements currently show 4.2.0 and Java 17–27 compatibility. Spring's 3.5.16 release announcement identifies the end of its open-source 3.5 releases, so older tutorials should not determine the baseline. These are observed versions on the research date, not a successfully compiled dependency lock. [Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html), [Spring 3.5 release announcement](https://spring.io/blog/2026/06/25/spring-boot-3-5-16-available-now/)

Boot 4 uses the Jackson 3 generation. Align networknt's 3.x line and CloudEvents' Jackson 3 module; do not override a managed Jackson version casually. Enable schema format assertions where the business contract needs them, and resolve schemas only from approved local resources. [Validator upgrade guide](https://github.com/networknt/json-schema-validator/blob/master/doc/upgrading.md), [validator documentation](https://github.com/networknt/json-schema-validator/blob/master/README.md), [CloudEvents Jackson 3](https://cloudevents.github.io/sdk-java/json-jackson3.html)

Resilience4j release notes include Boot 4 support, but the plan uses core APIs rather than starter annotations. If Camel is later added, Camel 4.19+ belongs to the Boot 4/Framework 7 generation and its curated BOM should guide alignment. [Resilience4j releases](https://github.com/resilience4j/resilience4j/releases), [Camel migration](https://camel.apache.org/manual/camel-4x-upgrade-guide-4_19.html), [Camel BOM](https://camel.apache.org/camel-spring-boot/4.22.x/index.html)

PostgreSQL 18 and Node 24 remain supported lines according to their official release policies. Pin patch versions after dependency checks; avoid floating latest tags in the finished project. [PostgreSQL versioning](https://www.postgresql.org/support/versioning/), [Node releases](https://nodejs.org/en/about/previous-releases)

## Build versus reuse

Build the domain-specific delivery lifecycle: acceptance and fan-out transaction, route selection, frozen preparation, failure classification, persistent due times, attempt history, replay rules, adapter contract, demonstration fixtures, and operations UI.

Reuse PostgreSQL's durability/locking/constraints, Spring transactions and HTTP infrastructure, the CloudEvents SDK, networknt schema engine, Resilience4j breakers, and telemetry/test/container libraries. Do not implement a circuit breaker, JSON Schema engine, HTTP connection pool, tracing protocol, or broker.

Do not add Camel and Spring Integration together. Do not layer a scheduler's automatic retries, Resilience4j Retry, Camel redelivery, and HTTP-client retries around the same request. Every layer must have a clear owner; an attempt shown in Relay must map to one bounded dispatch reservation.

## Scope choices and risks

Keep durable intake, independent fan-out, two outbound adapters, one inbound normalizer, retries/jitter/deadlines, per-target circuit and concurrency controls, DLQ/replay, schema validation and two simple mappings, destination idempotency, a functional dashboard, logs/metrics/traces, fault controls, crash-window tests, and developer documentation.

Defer Kafka and RabbitMQ runtime use; Avro and a schema registry; dynamic workflows and graphical mappings; a full client SDK in multiple languages; OAuth/multi-tenancy; Kubernetes and OCI; CDC; log aggregation; autoscaling; strict ordering; sagas and payment compensation. REST and webhooks both use HTTP; do not describe the MVP as multi-protocol messaging. Its asynchronous event processing is real, while broker interoperability is explicitly later work.

The main technical risks are custom worker correctness, ambiguous remote results, fair scheduling under a broken target, dependency alignment, and an unreliable demo. Address them early with real PostgreSQL tests, immutable delivery identities, capacity limits, a compatibility gate, and deterministic fault modes. Database capacity, volume loss, unlimited retention, process-local breaker state, and producer dual writes remain documented limitations.

The priority extension after a complete MVP is a Kafka ingress adapter. Persist an event and its destination deliveries before committing the consumer offset; redelivery uses the same ingress identity. If Relay later emits Kafka messages from database state, add an outbox. Neither extension should silently change the original HTTP delivery contract.

## Further implementation references

- [Enterprise Integration Patterns idempotent receiver](https://www.enterpriseintegrationpatterns.com/patterns/messaging/IdempotentReceiver.html) and [dead-letter channel](https://www.enterpriseintegrationpatterns.com/patterns/messaging/DeadLetterChannel.html): vocabulary for duplicate handling and terminal delivery routing.
- [React from scratch](https://react.dev/learn/build-a-react-app-from-scratch): a small Vite-based client is sufficient here.
- [Spring Testcontainers](https://docs.spring.io/spring-boot/reference/testing/testcontainers.html) and [Toxiproxy module](https://java.testcontainers.org/modules/toxiproxy/): real PostgreSQL wiring and network fault injection.
- [Compose profiles](https://docs.docker.com/compose/how-tos/profiles/): keep observability optional at runtime while still implemented and verified.
- [Tempo configuration](https://grafana.com/docs/tempo/latest/configuration/) and [local Compose deployment](https://grafana.com/docs/tempo/latest/set-up-for-tracing/setup-tempo/deploy/locally/docker-compose/): select monolithic mode with local storage; do not accidentally introduce its distributed mode's Kafka dependency.

The exact failure, idempotency and recovery contract is in [architecture.md](architecture.md). The executable acceptance criteria and dependency-ordered work are in [implementation-roadmap.md](implementation-roadmap.md).
