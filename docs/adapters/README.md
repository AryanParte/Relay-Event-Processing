# Adapter and receiver development

The `relay-adapter-api` module contains framework-independent contracts for **pure preparation** and **one delivery attempt**. It has no scheduler or database dependency. Relay supplies destination addresses, transport deadlines, persistence, receiver keys, tracing and retry scheduling.

| Contract | Responsibility |
| --- | --- |
| `RequestPreparer.prepare(String normalizedEventJson)` | Deterministically produce an immutable `PreparedRequest`; no I/O, clocks, random IDs or scheduling. Validate the target shape before returning. |
| `PreparedRequest` | Method, destination-relative path, content type, immutable headers and defensively copied body bytes. Addresses and credentials are runtime configuration. |
| `DeliveryAdapter.deliver(PreparedRequest, Transport)` | Call transport once; return `ACKNOWLEDGED`, `RETRYABLE` or `TERMINAL` with the HTTP status. Exceptions can represent ambiguous outcomes. |

Adapters must not mutate the ledger, perform hidden retries, replace idempotency keys, reinterpret old request bytes or log payloads. The runtime translates retryable/unknown results into durable schedules or terminal failure according to the stored cycle budget and deadline. It restores expired ownership and fences stale completions.

## Existing integrations

| Integration | Preparation / acknowledgement |
| --- | --- |
| Inventory REST | `inventory-rest:1` maps order data to `orderId` and `items`, validates the inventory schema, prepares `POST /api/v1/reservations`, expects HTTP 200. |
| Notification webhook | `json-webhook:1` validates and preserves the canonical envelope, prepares `POST /api/v1/notifications`, expects HTTP 200. |
| Order webhook ingress | `POST /webhooks/orders` normalizes business data with stable `X-Order-Event-Id` into canonical intake. [API contract](../api/README.md#order-webhook). |
| Independent audit example | `audit-webhook:1` acknowledges HTTP 204; depends only on the public adapter API at runtime and is not enabled by default. [Example source and tests](../../examples/adapter-example/README.md). |

Built-in delivery adapters classify 408, 429, 500, 502, 503 and 504 as retryable; other non-200 responses, including redirects, are terminal. Different acknowledgement semantics belong in a versioned adapter. A generic receiver's HTTP 202 would mean accepted there, not proof of its eventual business effect.

## Add an integration

1. Implement `RequestPreparer` with a stable ID/version, deterministic mapping, local target-schema validation and an absolute-path component relative to the configured destination (for example `/api/v1/audit`). Do not embed hostnames or secrets in the prepared request. Use [OrderRequestPreparers](../../relay-app/src/main/java/org/relay/app/routing/OrderRequestPreparers.java) as the built-in reference.
2. Implement `DeliveryAdapter` with the **same ID/version**. Current route planning stores the preparer's ID/version as the delivery adapter selector, and the preparer version as the transform version. Inspect [AuditAdapter](../../examples/adapter-example/src/main/java/org/relay/example/AuditAdapter.java) for the minimal delivery contract.
3. Register both as Spring beans available to `relay-app`. If they live in a separate module, add that module as an application dependency and explicitly register its beans; merely adding a Maven module does not activate it.
4. Add a route to [routes.yaml](../../relay-app/src/main/resources/routes.yaml) using the event type, destination ID, preparer ID and route version. There can be one destination per event type. New incoming event types also need explicit intake/schema support; routes alone do not expand the validated CloudEvents subset.
5. Configure the trusted receiver address and capacity. The current `DeliveryWorker` has a fixed inventory/notifications address map. A **third destination requires an explicit application configuration/code change**, plus any desired observability/control allowlist changes. There is no dynamic plugin discovery or arbitrary URL routing. Adding an adapter for an existing destination does not require a dispatcher switch on adapter IDs.
6. Test preparation, delivery classification and receiver semantics, then run the normal verification. Keep historical delivery adapter versions available while retained work can refer to them. The preparation registry selects one current preparer per ID; it does not re-prepare replayed requests.

Bump interpretation versions when mappings/contracts change. Each delivery freezes its route, adapter and transformation versions, exact body and key. Replay preserves that snapshot. Removing an old delivery adapter or pointing its destination at an incompatible receiver produces a configuration/delivery failure; do not silently reinterpret historical work.

## Extension verification checklist

- Deterministic output for the same canonical input; valid target shape; rejected invalid mappings; no network access during preparation.
- Exactly one transport call per adapter invocation, unchanged prepared bytes/headers, explicit supported acknowledgements and failure classifications.
- Stable receiver result under concurrent identical keys; conflicting content returns 409; an effect failure rolls back its inbox record too.
- Restart and timeout after commit preserve deduplication. Replayed work still uses the frozen request/version/key and leaves successful siblings unchanged.

Run the independent example with `./mvnw -pl examples/adapter-example -am test`; run the full build before distributing a changed platform. The example verifies the public delivery extension, not a complete third deployed service.

## Receiver semantics

Inventory and notifications expose only their configured business endpoint, plus `GET /api/v1/effects` (latest 100 effects). Each has its own database role/schema. Both require an `Idempotency-Key` of 1–256 ASCII letters, digits, periods, underscores, colons or hyphens.

The receiver fingerprints the endpoint plus exact UTF-8 body bytes. Equivalent reserialized JSON bytes can conflict; Relay retains the original bytes. In one transaction the receiver inserts the unique inbox key, stable result and simulated effect. Concurrent identical requests wait on the unique key, then return the committed HTTP 200 result. Changed bytes return 409; failed effect insertion rolls back the inbox. Retention of both inbox and effect is required.

`effectId` identifies a durable simulated reservation or received notification, not actual stock fulfillment or email delivery. Distinct producer identities can represent duplicate business intent. A header alone does not make an arbitrary remote API idempotent. [Fault modes](../reliability/fault-verification.md) expose both sides of the commit boundary.

## Transport metadata

Reserve `Idempotency-Key` for Relay's stable delivery identity. Reserve `traceparent`, `tracestate` and `baggage` for runtime context: transport replaces trace headers and drops stored baggage. Frozen body/business headers/key remain unchanged. Receivers use current HTTP context, including on replay, rather than a frozen envelope's original trace context. Request deadlines cannot revoke a remote effect; [ownership](../reliability/ownership.md) and [retries](../reliability/retries.md) explain recovery.
