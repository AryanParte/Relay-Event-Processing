package org.relay.app.intake;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.relay.app.routing.PlannedDelivery;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import static org.relay.app.intake.EventViews.*;

@Repository
public class EventStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final org.relay.app.dispatch.RetryPolicy retry;
    private final org.relay.app.operations.AdmissionGuard admission;

    public EventStore(JdbcTemplate jdbc, JsonMapper json, org.relay.app.dispatch.RetryPolicy retry, org.relay.app.operations.AdmissionGuard admission) {
        this.admission=admission;
        this.jdbc = jdbc;
        this.json = json;
        this.retry = retry;
    }

    public Optional<Receipt> existing(ParsedEvent candidate) {
        var rows = jdbc.query("""
                SELECT id, (envelope - 'traceparent' - 'tracestate') = CAST(? AS jsonb) AS equivalent
                FROM relay.events WHERE source = ? AND producer_id = ?
                """, (rs, row) -> new Existing(rs.getObject("id", UUID.class), rs.getBoolean("equivalent")),
                candidate.semanticJson(), candidate.source(), candidate.producerId());
        if (rows.isEmpty()) return Optional.empty();
        if (!rows.getFirst().equivalent()) {
            throw new ApiException(409, "IDENTITY_CONFLICT",
                    "This source and id already identify an event with different content");
        }
        return Optional.of(receipt(rows.getFirst().id(), true));
    }

    /** The proxy commits this entire method before the HTTP layer can return acceptance. */
    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 10)
    public Receipt create(ParsedEvent candidate, List<PlannedDelivery> plans) {
        UUID eventId = UUID.randomUUID();
        var inserted = jdbc.query("""
                INSERT INTO relay.events (id, source, producer_id, type, schema_uri, schema_version, envelope,trace_parent,trace_state)
                VALUES (?, ?, ?, ?, ?, '1', CAST(? AS jsonb),?,?)
                ON CONFLICT (source, producer_id) DO NOTHING RETURNING id
                """, (rs, row) -> rs.getObject("id", UUID.class), eventId, candidate.source(),
                candidate.producerId(), candidate.envelope().path("type").asString(),
                candidate.envelope().path("dataschema").asString(), candidate.json(),
                org.relay.app.observability.RelayTelemetry.carrier().get("traceparent"),org.relay.app.observability.RelayTelemetry.carrier().get("tracestate"));
        if (inserted.isEmpty()) {
            // This separate statement gets a new READ COMMITTED snapshot after a concurrent winner.
            // A single insert/fallback CTE could miss that newly committed row.
            return existing(candidate).orElseThrow(() -> new IllegalStateException("Winning event is missing"));
        }
        admission.requireCapacity(plans.size()); // Only new identities; failures roll back the tentative event too.
        for (var plan : plans) {
            var request = plan.request();
            if (request.headers().keySet().stream().anyMatch("Idempotency-Key"::equalsIgnoreCase)) {
                throw new IllegalStateException("Request preparers must not assign delivery identity");
            }
            UUID deliveryId = UUID.randomUUID();
            String key = "relay-delivery-" + deliveryId;
            var headers = new LinkedHashMap<>(request.headers());
            headers.put("Idempotency-Key", key);
            jdbc.update("""
                    INSERT INTO relay.deliveries
                    (id, event_id, destination_id, adapter_id, adapter_version, route_version, transform_version,
                     request_method, request_path, request_content_type, request_headers, request_body, idempotency_key,max_attempts,cycle_deadline,cycle_trace_parent,cycle_trace_state)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, clock_timestamp()+(? * interval '1 millisecond'),?,?)
                    """, deliveryId, eventId, plan.destinationId(), plan.adapterId(), plan.adapterVersion(),
                    plan.routeVersion(), plan.transformVersion(), request.method(), request.path(),
                    request.contentType(), json.writeValueAsString(headers), request.body(), key,retry.maxAttempts,retry.cycleMs,
                    org.relay.app.observability.RelayTelemetry.carrier().get("traceparent"),org.relay.app.observability.RelayTelemetry.carrier().get("tracestate"));
        }
        return receipt(eventId, false);
    }

    public Receipt receipt(UUID id, boolean duplicate) {
        var rows = jdbc.query("SELECT id, source, producer_id, type, accepted_at FROM relay.events WHERE id = ?",
                (rs, row) -> new EventRow(rs.getObject("id", UUID.class), rs.getString("source"),
                        rs.getString("producer_id"), rs.getString("type"),
                        rs.getObject("accepted_at", OffsetDateTime.class)), id);
        if (rows.isEmpty()) throw new ApiException(404, "EVENT_NOT_FOUND", "Event receipt not found");
        var event = rows.getFirst();
        var deliveries = jdbc.query("""
                SELECT id, destination_id, status FROM relay.deliveries WHERE event_id = ? ORDER BY destination_id
                """, (rs, row) -> new DeliverySummary(rs.getObject("id", UUID.class),
                rs.getString("destination_id"), rs.getString("status")), id);
        return new Receipt(event.id(), event.source(), event.producerId(), event.type(), event.acceptedAt(),
                aggregate(deliveries.stream().map(DeliverySummary::status).toList()), duplicate, deliveries);
    }

    public EventPage list(int limit, int offset, String query, String status) {
        var sql=new StringBuilder("""
            SELECT * FROM (
                SELECT e.id,e.source,e.producer_id,e.type,e.accepted_at,count(d.id) AS delivery_count,
                    CASE WHEN bool_and(d.status='DELIVERED') THEN 'DELIVERED'
                         WHEN bool_or(d.status='DEAD_LETTER') THEN 'FAILED'
                         WHEN bool_and(d.status='PENDING') THEN 'PENDING' ELSE 'PROCESSING' END AS status
                FROM relay.events e JOIN relay.deliveries d ON d.event_id=e.id
            """);
        var args=new java.util.ArrayList<Object>();
        if(query!=null && !query.isBlank()) {
            sql.append(" WHERE position(lower(?) in lower(e.source))>0 OR position(lower(?) in lower(e.producer_id))>0 OR position(lower(?) in e.id::text)>0");
            args.add(query.strip());args.add(query.strip());args.add(query.strip());
        }
        sql.append(" GROUP BY e.id) summaries WHERE 1=1");
        if(status!=null) {sql.append(" AND status=?");args.add(status);}
        sql.append(" ORDER BY accepted_at DESC,id DESC LIMIT ? OFFSET ?");args.add(limit+1);args.add(offset);
        var events=jdbc.query(sql.toString(),(rs,row)->new EventSummary(rs.getObject("id",UUID.class),rs.getString("source"),
            rs.getString("producer_id"),rs.getString("type"),rs.getObject("accepted_at",OffsetDateTime.class),
            rs.getString("status"),rs.getInt("delivery_count")),args.toArray());
        return new EventPage(events.subList(0,Math.min(limit,events.size())),limit,offset,events.size()>limit);
    }

    public DeliveryDetail delivery(UUID id) {
        var rows = jdbc.query("SELECT * FROM relay.deliveries WHERE id = ?", this::deliveryView, id);
        if (rows.isEmpty()) throw new ApiException(404, "DELIVERY_NOT_FOUND", "Delivery not found");
        return rows.getFirst();
    }

    public java.util.Map<String,Object> deliveries(int limit,int offset,String status,String destination,UUID event) {
        var sql=new StringBuilder("""
            SELECT d.id AS "deliveryId",d.event_id AS "eventId",d.destination_id AS "destinationId",d.status,
                d.cycle,d.attempts_reserved AS "attemptsReserved",d.max_attempts AS "maxAttempts",
                d.created_at AS "createdAt",d.next_attempt_at AS "nextAttemptAt",d.cycle_deadline AS "cycleDeadline",
                d.last_outcome AS "lastOutcome",d.last_http_status AS "lastHttpStatus",e.source,e.producer_id AS "producerId"
            FROM relay.deliveries d JOIN relay.events e ON e.id=d.event_id WHERE 1=1
            """);
        var args=new java.util.ArrayList<Object>();
        if(status!=null) {sql.append(" AND d.status=?");args.add(status);}
        if(destination!=null) {sql.append(" AND d.destination_id=?");args.add(destination);}
        if(event!=null) {sql.append(" AND d.event_id=?");args.add(event);}
        sql.append(" ORDER BY d.created_at DESC,d.id DESC LIMIT ? OFFSET ?");args.add(limit+1);args.add(offset);
        var rows=jdbc.queryForList(sql.toString(),args.toArray());
        return java.util.Map.of("items",rows.subList(0,Math.min(limit,rows.size())),"limit",limit,"offset",offset,"hasMore",rows.size()>limit);
    }

    // Each response is internally consistent, even if a worker/replay commits between its queries.
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=5)
    public java.util.Map<String,Object> history(UUID id,int limit,int attemptOffset,int historyOffset,int replayOffset) {
        var rows=jdbc.queryForList("SELECT substring(cycle_trace_parent from 4 for 32) AS trace_id, status,cycle, attempts_reserved, max_attempts, lease_until, cycle_deadline, next_attempt_at FROM relay.deliveries WHERE id=?",id);
        if(rows.isEmpty()) throw new ApiException(404,"DELIVERY_NOT_FOUND","Delivery not found");
        var result=new LinkedHashMap<String,Object>();
        result.put("ownership",rows.getFirst());
        var attempts=jdbc.queryForList("SELECT id, cycle, ordinal, reserved_at, finished_at, outcome, http_status, trace_id, span_id FROM relay.delivery_attempts WHERE delivery_id=? ORDER BY cycle,ordinal LIMIT ? OFFSET ?",id,limit+1,attemptOffset);
        var history=jdbc.queryForList("SELECT id, cycle, claim_token, occurred_at, kind, status, replay_request_id FROM relay.delivery_history WHERE delivery_id=? ORDER BY id LIMIT ? OFFSET ?",id,limit+1,historyOffset);
        var replays=jdbc.queryForList("SELECT request_id,expected_cycle,resulting_cycle,accepted_at,cycle_deadline,max_attempts FROM relay.replay_operations WHERE delivery_id=? ORDER BY resulting_cycle LIMIT ? OFFSET ?",id,limit+1,replayOffset);
        result.put("attempts",attempts.subList(0,Math.min(limit,attempts.size())));
        result.put("history",history.subList(0,Math.min(limit,history.size())));
        result.put("replays",replays.subList(0,Math.min(limit,replays.size())));
        result.put("pagination",java.util.Map.of("limit",limit,"attemptOffset",attemptOffset,"historyOffset",historyOffset,
            "replayOffset",replayOffset,"attemptsHasMore",attempts.size()>limit,"historyHasMore",history.size()>limit,"replaysHasMore",replays.size()>limit));
        return result;
    }

    private DeliveryDetail deliveryView(ResultSet rs, int row) throws SQLException {
        return new DeliveryDetail(rs.getObject("id", UUID.class), rs.getObject("event_id", UUID.class),
                rs.getString("destination_id"), rs.getString("status"), rs.getString("idempotency_key"),
                rs.getString("adapter_id"), rs.getString("adapter_version"), rs.getString("route_version"),
                rs.getString("transform_version"), new RequestView(rs.getString("request_method"),
                rs.getString("request_path"), rs.getString("request_content_type"),
                json.readTree(rs.getString("request_headers")), json.readTree(rs.getBytes("request_body"))), rs.getString("last_outcome"), (Integer)rs.getObject("last_http_status"));
    }

    private static String aggregate(List<String> states) {
        if(states.stream().allMatch("DELIVERED"::equals)) return "DELIVERED";
        if(states.contains("DEAD_LETTER")) return "FAILED";
        if(states.stream().allMatch("PENDING"::equals)) return "PENDING";
        return "PROCESSING";
    }
    private record Existing(UUID id, boolean equivalent) {}
    private record EventRow(UUID id, String source, String producerId, String type, OffsetDateTime acceptedAt) {}
}
