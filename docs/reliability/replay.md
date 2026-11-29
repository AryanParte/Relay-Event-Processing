# Dead-letter investigation and replay

Relay supports delivery search, paginated history, and one-delivery replay. A dead letter is a durable delivery state in PostgreSQL, not another queue or a copied payload. The [operational dashboard](../../dashboard/README.md) uses these APIs for investigation and recovery.

## Investigate

`GET /api/v1/deliveries?status=DEAD_LETTER&destinationId=inventory&limit=20&offset=0` returns delivery summaries, producer identity, current cycle/budget, deadline, next due time and last outcome. All filters are optional exact matches: `status`, `destinationId`, `eventId`. Results sort by creation time descending, then UUID descending. Limit is 1–100 (default 20), offset is 0–10000; `hasMore` indicates another page at the time of the query. An unknown but syntactically valid destination returns an empty page, so removed destinations can still be investigated. Request bodies are only in the per-delivery detail endpoint.

`GET /api/v1/deliveries/{id}/history?limit=100&attemptOffset=0&historyOffset=0&replayOffset=0` returns `ownership`, `attempts`, `history`, `replays` and `pagination`. Attempts sort by cycle/ordinal, transitions by history ID, replay receipts by resulting cycle, all oldest first. The three independent offsets default to zero and must be nonnegative integers. Advance only the offset of the list being traversed, by the number of returned entries. Limit is 1–100 (default 100). The matching `attemptsHasMore`, `historyHasMore`, and `replaysHasMore` flags tell you whether to continue. Each response uses one consistent database snapshot. Fields inside the historical lists retain SQL snake_case for compatibility with the existing endpoint.

Offset pages across separate requests are live views, not an export snapshot. Search results can move when intake/replay changes filter membership. Append-only history lists do not lose existing entries, but may gain entries while paging. No automatic deletion exists; deep offsets and growing storage are an MVP limitation. No expensive total count is returned.

## Submit a replay

Read `ownership.status` and `ownership.cycle`, restore the receiver or required configuration, then send:

```http
POST /api/v1/deliveries/DELIVERY_UUID/replays
Content-Type: application/json

{"requestId":"79000f05-f8a3-4b63-a28e-a2695c325122","expectedCycle":1}
```

Generate a new UUID for each intentional operator action. Retain it and the exact delivery/cycle parameters for retries. The request is an uncompressed UTF-8 JSON object with exactly these two fields, at most 1024 bytes. Duplicate keys, extra fields, trailing JSON, noninteger cycles and malformed UUIDs are rejected. `expectedCycle` is 1–2147483646.

- `202`: a new replay committed. The receipt contains `requestId`, `deliveryId`, `expectedCycle`, `resultingCycle`, `acceptedAt`, `cycleDeadline`, and `maxAttempts`.
- `200`: this exact operation already committed; the same stored receipt is returned, including after successful delivery, another cycle, or a process restart. It is an acceptance receipt, not live delivery state.
- `409 REPLAY_ID_CONFLICT`: the globally unique request ID was used for a different delivery or expected cycle.
- `409 REPLAY_NOT_ELIGIBLE`: a new command did not find DEAD_LETTER at the expected cycle. Active and delivered work cannot be replayed.
- `404`: delivery not found; `400`: invalid command/query; `413`: oversized command; `415`: unsupported content representation; `503`: storage unavailable and acceptance may be uncertain. Retry uncertain requests with the same ID and parameters.

All inspection/replay responses use `Cache-Control: no-store`. The APIs are local operational controls without public authentication; do not expose the local demo as a public service.

## Transaction and concurrency contract

The replay service first resolves a stored request ID, then locks the delivery row and resolves that ID again after any lock wait. The second lookup handles a simultaneous identical command whose winner committed while the loser waited. The row must be DEAD_LETTER at the expected cycle for a new operation. A unique request-ID insert also arbitrates concurrent reuse across different deliveries. PostgreSQL READ COMMITTED ensures a losing insert can observe the committed winner in its next statement.

The operation receipt, guarded DEAD_LETTER → PENDING transition, and linked `REPLAY_ACCEPTED` history entry commit together. Any failure rolls all three back. The new cycle resets reservations to zero and takes a fresh deadline and attempt budget from the current retry policy. It clears obsolete ownership and current outcome fields and becomes due immediately. Existing attempts/transitions remain available. A concurrent new command can create only one next cycle; an older worker's cycle/token guards cannot modify it.

Replay never invokes the route planner or transformation code. It preserves the event, delivery and destination identities, method/path/content type, exact body bytes, headers, adapter/route/transform versions, and receiver idempotency key. Successful siblings are untouched. Request editing requires a new event and may create new business effects.

A replay is accepted independently of current worker availability/configuration. If its historical adapter or destination is unavailable, the existing maintenance scan returns it to DEAD_LETTER with `CONFIGURATION_ERROR`; it is never silently upgraded or rerouted. A disabled worker leaves it pending until enabled. Operators must preserve the configured destination's logical receiver identity; Relay cannot detect an administrator repointing a URL to a different service.

The database guards prevent stale local state writes; they cannot cancel an earlier remote request. Retaining the receiver's transactional inbox and effect ledger for the entire replay lifetime prevents duplicate effects in the demonstrated receivers. A third-party service that ignores the stable key can repeat effects. Replay receipts, identities and history are retained indefinitely in this MVP; losing the database volume loses the records. There is no universal exactly-once guarantee.

## Verification

`ReplayIntegrationTest` uses real PostgreSQL and HTTP to verify concurrent identical/distinct requests, global request-ID conflicts, duplicate resolution after success, successful-sibling isolation, stale-worker fencing, rollback on audit failure, frozen historical versions, missing adapter termination, and search/history pagination and validation.

After building and starting the local stack, `python3 scripts/verify-phase6-replay.py` stops inventory, waits for real retry exhaustion, restarts Relay with a dead letter, restores inventory, submits concurrent replay requests, and verifies recovery, unchanged sibling history, stable request/key and one effect per receiver. It restarts Relay again and checks the persisted replay receipt. The script creates synthetic records, preserves the database volume and restores services in `finally`.
