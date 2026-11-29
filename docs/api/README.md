# Relay intake API

The intake API accepts an order event and durably records its destination requests. A new submission returns `202` after the event and **both** delivery intents commit in PostgreSQL. Compose runs a leased dispatcher with persistent bounded retries after acceptance. A receipt confirms durable intent; inspect it to see receiver delivery outcomes.

The machine-readable contract is [openapi.yaml](openapi.yaml). The running application serves it at [`/api/openapi.yaml`](http://localhost:8080/api/openapi.yaml). This document covers the intake and inspection API; operational health endpoints are separate.

## Submit an order

From the project root, with Relay running locally:

```sh
curl -i http://localhost:8080/api/v1/events \
  -H 'Content-Type: application/cloudevents+json' \
  --data-binary @examples/order-created.json
```

The response includes `Location: /api/v1/events/{eventId}` and a receipt:

```json
{
  "eventId": "8ba18cf7-b2b4-4d20-ab09-e18b19cdeed9",
  "source": "urn:relay:examples:orders",
  "id": "order-created-1001",
  "type": "dev.relay.order.created.v1",
  "acceptedAt": "2026-11-28T18:00:00Z",
  "status": "PENDING",
  "duplicate": false,
  "deliveries": [
    {
      "deliveryId": "aa309920-4fd1-4a96-b38c-9eed6ba1c061",
      "destinationId": "inventory",
      "status": "PENDING"
    },
    {
      "deliveryId": "e2ea3dd7-348f-4bba-8c4e-357d02e272db",
      "destinationId": "notifications",
      "status": "PENDING"
    }
  ]
}
```

These IDs and the timestamp are illustrative. Use the values returned by your local instance; delivery array order is not part of the contract. The inventory request contains `orderId` and `items`. The notification request contains the accepted CloudEvents envelope. Both requests are prepared and target-schema validated before acceptance, then stored with their adapter, route, and transformation versions.

Repeat the same command to receive `200` with the original IDs, acceptance timestamp, and `duplicate: true`. To submit a distinct event, change `id` and the business order fields together. Reusing the same `source` and `id` for different content returns `409`.

## Inspect accepted work

```sh
curl -sS 'http://localhost:8080/api/v1/events?limit=20&offset=0'
curl -sS http://localhost:8080/api/v1/events/EVENT_UUID
curl -sS http://localhost:8080/api/v1/deliveries/DELIVERY_UUID
```

Replace the placeholders with returned IDs. Listing defaults to `limit=20` and `offset=0`; the accepted ranges are `1..100` and `0..10000`. It returns an `items` array plus the requested `limit` and `offset`, without a total count. An event detail response uses the same receipt shape as submission, with `duplicate: false` because it is a read. Processing status reflects the current deliveries. Delivery detail exposes its stable `idempotencyKey`, version metadata, and immutable `preparedRequest`: method, relative path, content type, headers, and JSON body. Destination addresses and credentials are runtime configuration, not part of the prepared request.

## Input contract

Relay supports a deliberately limited CloudEvents 1.0 structured JSON envelope:

- Required attributes: `specversion`, `source`, `id`, `type`, `datacontenttype`, `dataschema`, and object-valued `data`.
- Supported type: `dev.relay.order.created.v1`; supported schema: `urn:relay:schema:order-created:1`; data content type: `application/json`.
- Optional attributes: `time`, `subject`, `traceparent`, and `tracestate`. Additional envelope or business properties are rejected for new events.
- Business data: `orderId`, `customerId`, and a nonempty `items` array of objects containing `sku` and positive integer `quantity`. Exact bounds are in the OpenAPI schema.
- Send UTF-8 JSON using `Content-Type: application/cloudevents+json`. JSON request bodies are limited to 256 KiB, including requests without a `Content-Length` header. Compressed request bodies are unsupported.
- `source` is limited to 512 characters and 1,024 UTF-8 bytes; `id` is limited to 128 characters and 256 UTF-8 bytes. These are exact, case-sensitive identity strings.
- Duplicate object keys, trailing JSON values, excessive nesting, null characters, unpaired Unicode surrogates, and unsupported numeric ranges are rejected. Nesting is limited to 64; numeric input is bounded before PostgreSQL conversion. Payload validation does not fetch remote schemas or follow URLs from the event.

This is a subset of CloudEvents, not a general CloudEvents ingestion gateway. Binary-mode CloudEvents, `data_base64`, batches, and arbitrary event types are not implemented.

## Identity and retry behavior

`(source, id)` identifies an event. Relay compares parsed JSON using PostgreSQL `jsonb` equality: object key order, whitespace, and numerically equal representations such as `1` and `1.0` do not change content. Array order matters. Only the top-level `traceparent` and `tracestate` attributes are excluded from this comparison. Missing attributes and explicitly supplied attributes differ; for example, adding `time` changes the event. Relay does not generate a producer event timestamp.

An existing identity is checked before current event-schema validation and route preparation. An identical retransmission returns the original receipt and original prepared requests even if configuration or supported schemas have changed since acceptance. It does not create new deliveries or modify stored trace context. Basic parsing, identity, encoding, and resource limits still apply to every request. A different payload under the same identity conflicts rather than being reinterpreted using new routing rules.

For concurrent identical submissions, the database uniqueness constraint arbitrates acceptance: one request creates the event, and the others resolve to its receipt. The transaction contains the event and all destination intents, so failed preparation or a failed transaction cannot leave a partially accepted fan-out.

If the client loses its response or receives `503`, retry with the **same source, ID, and content**. A database failure can leave the client uncertain whether commit succeeded. The retry either creates the event or retrieves the committed receipt. Generating a new ID for that retry can create a second event. Intake deduplication is separate from receiver idempotency, which phase 3 implements in the simulated receivers. No exactly-once delivery or side-effect guarantee is made.

## Errors

Errors use a consistent JSON body:

```json
{
  "code": "INVALID_EVENT_DATA",
  "message": "Order data validation failed",
  "violations": [
    {"path": "/data/items/0/quantity", "message": "must be a positive integer"}
  ]
}
```

The example illustrates the shape; read the actual returned `code`, message, and violations for a failure. An error can have an empty `violations` array. Clients should branch on HTTP status and code rather than matching message wording.

| Status | Meaning | Action |
| --- | --- | --- |
| `400` | Malformed JSON, invalid identifier, or invalid query parameter | Correct the request. |
| `404` | Event or delivery ID is not present | Check the requested ID. |
| `409` | An accepted source/ID was reused with different content | Preserve the original event; use a distinct identity only for a genuinely new event. |
| `413` | Request body exceeds 256 KiB | Reduce the payload. |
| `415` | Unsupported request media type, charset, or content encoding | Send UTF-8 structured CloudEvents JSON without compression. |
| `422` | Invalid envelope/data, unsupported type/schema, no route, or invalid prepared target payload | Correct the event or the local configuration. |
| `503` | Database unavailable or persistence outcome uncertain | Retry the same identity and content. |

The local MVP does not provide authentication or tenancy isolation. Run it using the documented loopback-bound deployment; these inspection endpoints expose event and prepared-request data.

## Phase 3 additions (supersede phase 2 status descriptions above)

Compose now runs one-attempt delivery. Delivery detail adds nullable `lastOutcome` and `lastHttpStatus`. Status can advance to IN_FLIGHT, DELIVERED or DEAD_LETTER; event aggregates are PENDING, PROCESSING, DELIVERED or FAILED. A duplicate preserves identities and request snapshots but returns current processing status. Retries/replay and crash reclamation remain later work. See the [adapter/receiver guide](../adapters/README.md).

`POST /webhooks/orders` accepts the order data object directly (`orderId`, `customerId`, `items`), with `Content-Type: application/json` and stable `X-Order-Event-Id`. Relay supplies source `urn:relay:webhooks:orders`, the supported event type/schema and no changing timestamp. The same intake path handles validation, duplicates and transaction boundaries. The request body limit is 256 KiB. HTTP statuses and receipts match canonical intake; missing/invalid IDs return 400. The producer must reuse the ID on retransmission.

## Phase 4 ownership and history

Dispatch now reserves durable attempts under a token and lease. Expired ownership is recovered using the same request/key; UNKNOWN attempts remain inspectable. `GET /api/v1/deliveries/{id}/history` exposes ownership metadata, attempts and transitions (100 entries each). See [ownership and crash recovery](../reliability/ownership.md). The phase 3 one-attempt failure policy remains for observed HTTP errors; general retry scheduling and replay are not implemented yet.

## Phase 5 retries and destination state

Transient HTTP/transport failures now schedule durable retries with full jitter and supported Retry-After delays, subject to stored budgets/deadlines. Permanent or exhausted work becomes DEAD_LETTER. `GET /api/v1/destinations` exposes local circuit/capacity state and diagnostic counters; history ownership metadata includes `next_attempt_at`. See [retry and isolation contract](../reliability/retries.md). Earlier phase3/4 descriptions of terminal handling for every observed failure are historical.

## Phase 6 investigation and replay

`GET /api/v1/deliveries` searches by optional exact `status`, `destinationId`, and `eventId`, with `limit` (1–100, default 20), `offset` (0–10000, default 0), and `hasMore`. History now includes replay receipts and pagination: `limit` (1–100, default 100), independent nonnegative `attemptOffset`, `historyOffset`, `replayOffset`, and corresponding HasMore flags.

`POST /api/v1/deliveries/{id}/replays` accepts exactly `{"requestId":"UUID","expectedCycle":1}` as application/json (1024-byte maximum). A new dead-letter replay returns202; an identical repeat returns200 with the original receipt even after delivery succeeds. Reusing the global request ID for different parameters or replaying active/delivered work returns409. Retry uncertain responses with the same command. Frozen requests/keys and successful siblings stay unchanged.

See [the replay contract](../reliability/replay.md) for pagination, concurrency, configuration behavior, errors and verification. Earlier phase summaries describe their historical scope.

## Phase 7 operational visibility

`GET /api/v1/overview` returns authoritative event/delivery/attempt/replay totals, state counts, per-destination counts and oldest active age from one PostgreSQL snapshot. History ownership adds nullable `trace_id`; attempts add nullable `trace_id` and `span_id`. These fields are absent only in historical saved responses; migrated database rows expose null when no context exists.

New event identities can receive503 `CAPACITY_EXCEEDED` when observed active deliveries plus fan-out exceed the configured high-water limit (default10000). Duplicates resolve before this guard. Rejection rolls back tentative intent; retry with the same producer identity. Concurrent distinct intake can overshoot this approximate guard. Replay can recover retained work at capacity.

See [observability and operational controls](../observability/README.md) for trace lookup, metrics, readiness, optional local monitoring and verification.

## Operational UI and local controls (phase 8)

Open Relay's root page for event/delivery investigation, timelines and replay. `GET /api/v1/events` now supports `q` (literal case-insensitive substring of source, producer ID or receipt UUID, max128 characters) and aggregate `status` (PENDING, PROCESSING, DELIVERED, FAILED). Pages include `hasMore`, use the existing bounds and sort newest first. Offset pagination remains a live view. Search scans retained event metadata and is intended for MVP volumes.

`GET /api/v1/demo` reports whether local controls are enabled plus the two allowlisted receiver snapshots. `PUT /api/v1/demo/destinations/{destinationId}/mode?value=HEALTHY|UNAVAILABLE|TIMEOUT_BEFORE_COMMIT|COMMIT_THEN_TIMEOUT` sets an absolute mode. Controls default off, with explicit local Compose enablement. An unavailable control response is502 and may follow an applied change; retrying the same mode is safe. An unreachable receiver's mode is unknown, not assumed healthy. The receiver-side endpoint is GET/PUT `/api/v1/demo/mode` with the same `value` query on PUT. It returns404 when disabled. See [dashboard operations](../../dashboard/README.md) for scope, persistence and local-only limits. [OpenAPI0.9.0](openapi.yaml) describes the Relay endpoints.

Phase9 adds fixed3s pre-commit and post-commit response-delay modes. A transaction-winning insert alone triggers the post-commit delay; identical duplicates return promptly, including after restart. Mode changes preserve all inbox/effect data. See the [fault contract](../reliability/fault-verification.md).
