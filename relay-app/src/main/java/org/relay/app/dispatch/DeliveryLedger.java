package org.relay.app.dispatch;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import org.relay.adapter.PreparedRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** All ownership transitions are short transactions; database time is authoritative. */
@Service
public class DeliveryLedger {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    private final RetryPolicy retry;
    private final org.relay.app.observability.RelayTelemetry telemetry;
    public DeliveryLedger(JdbcTemplate jdbc, JsonMapper json, RetryPolicy retry, org.relay.app.observability.RelayTelemetry telemetry) { this.jdbc=jdbc; this.json=json; this.retry=retry; this.telemetry=telemetry; }

    @Transactional(timeout=5)
    public Optional<Claim> claim(String destination) {
        UUID token=UUID.randomUUID();
        var rows=jdbc.query("""
            UPDATE relay.deliveries SET status='IN_FLIGHT',claim_token=?,
                lease_until=clock_timestamp()+interval '10 seconds'
            WHERE id=(SELECT id FROM relay.deliveries
                WHERE destination_id=? AND status IN ('PENDING','RETRY_WAIT')
                AND next_attempt_at<=clock_timestamp() AND cycle_deadline>clock_timestamp()
                AND attempts_reserved<max_attempts
                ORDER BY next_attempt_at,id FOR UPDATE SKIP LOCKED LIMIT 1)
            RETURNING *
            """,this::readClaim,token,destination);
        if(rows.isEmpty()) return Optional.empty();
        var claim=rows.getFirst();
        history(claim,"CLAIMED","IN_FLIGHT");
        return Optional.of(claim);
    }

    @Transactional(timeout=5)
    public boolean reserve(Claim claim) {
        // Lock first so concurrent reservations of the same claim observe the winner's insert.
        jdbc.query("SELECT id FROM relay.deliveries WHERE id=? FOR UPDATE",(rs,n)->rs.getObject(1),claim.id());
        var numbers=jdbc.query("""
            UPDATE relay.deliveries SET attempts_reserved=attempts_reserved+1
            WHERE id=? AND claim_token=? AND cycle=? AND status='IN_FLIGHT'
              AND lease_until>clock_timestamp()+interval '2 seconds'
              AND cycle_deadline>clock_timestamp()+interval '2 seconds'
              AND attempts_reserved<max_attempts
              AND NOT EXISTS (SELECT 1 FROM relay.delivery_attempts WHERE id=?)
            RETURNING attempts_reserved
            """,(rs,n)->rs.getInt(1),claim.id(),claim.token(),claim.cycle(),claim.token());
        if(numbers.isEmpty()) return false;
        jdbc.update("INSERT INTO relay.delivery_attempts(id,delivery_id,cycle,ordinal,trace_id,span_id) VALUES (?,?,?,?,?,?)",
            claim.token(),claim.id(),claim.cycle(),numbers.getFirst(),org.relay.app.observability.RelayTelemetry.traceId(),org.relay.app.observability.RelayTelemetry.spanId());
        history(claim,"RESERVED","IN_FLIGHT");
        return true;
    }

    @Transactional(timeout=5)
    public boolean complete(Claim claim,String outcome,Integer httpStatus) {
        return completeInternal(claim,outcome,httpStatus,null);
    }
    @Transactional(timeout=5)
    public boolean complete(Claim claim,String outcome,Integer httpStatus,String retryAfter) {
        return completeInternal(claim,outcome,httpStatus,retryAfter);
    }
    private boolean completeInternal(Claim claim,String outcome,Integer httpStatus,String retryAfter) {
        var rows=jdbc.query("""
            SELECT attempts_reserved,max_attempts,cycle_deadline,clock_timestamp() AS db_now
            FROM relay.deliveries WHERE id=? AND claim_token=? AND cycle=? AND status='IN_FLIGHT'
                AND lease_until>clock_timestamp() AND cycle_deadline>clock_timestamp()
                AND EXISTS (SELECT 1 FROM relay.delivery_attempts WHERE id=? AND outcome='RESERVED')
            FOR UPDATE
            """,(rs,n)->retry.decide(outcome,rs.getInt(1),rs.getInt(2),
                rs.getTimestamp(4).toInstant(),rs.getTimestamp(3).toInstant(),retryAfter),
                claim.id(),claim.token(),claim.cycle(),claim.token());
        if(rows.isEmpty()) return false;
        var decision=rows.getFirst();
        int changed=jdbc.update("""
            UPDATE relay.deliveries SET status=?,last_outcome=?,last_http_status=?,claim_token=NULL,lease_until=NULL,next_attempt_at=CASE WHEN ?='RETRY_WAIT' THEN ? ELSE next_attempt_at END
            WHERE id=? AND claim_token=? AND cycle=? AND status='IN_FLIGHT'
                AND lease_until>clock_timestamp() AND cycle_deadline>clock_timestamp()
            """,decision.status(),outcome,httpStatus,decision.status(),java.sql.Timestamp.from(decision.due()),claim.id(),claim.token(),claim.cycle());
        if(changed==0) return false;
        jdbc.update("UPDATE relay.delivery_attempts SET outcome=?,http_status=?,finished_at=clock_timestamp() WHERE id=?",outcome,httpStatus,claim.token());
        history(claim,decision.reason(),decision.status());
        return true;
    }

    @Transactional(timeout=5)
    public boolean defer(Claim claim,String reason,long delayMs) {
        if(delayMs<1 || delayMs>60000) throw new IllegalArgumentException("Invalid deferral");
        int changed=jdbc.update("""
            UPDATE relay.deliveries SET status='RETRY_WAIT',claim_token=NULL,lease_until=NULL,
                next_attempt_at=clock_timestamp()+(? * interval '1 millisecond'),last_outcome=?
            WHERE id=? AND claim_token=? AND cycle=? AND status='IN_FLIGHT' AND lease_until>clock_timestamp()
                AND NOT EXISTS (SELECT 1 FROM relay.delivery_attempts WHERE id=?)
            """,delayMs,reason,claim.id(),claim.token(),claim.cycle(),claim.token());
        if(changed==0) return false;
        history(claim,reason,"RETRY_WAIT");return true;
    }

    @Transactional(timeout=5)
    public boolean dispatchStarted(Claim claim) {
        var rows=jdbc.query("""
            SELECT id FROM relay.deliveries WHERE id=? AND claim_token=? AND cycle=? AND status='IN_FLIGHT'
                AND lease_until>clock_timestamp()+interval '2 seconds' AND cycle_deadline>clock_timestamp()+interval '2 seconds'
                AND EXISTS (SELECT 1 FROM relay.delivery_attempts WHERE id=? AND outcome='RESERVED') FOR UPDATE
            """,(rs,n)->rs.getObject(1),claim.id(),claim.token(),claim.cycle(),claim.token());
        if(rows.isEmpty()) return false;
        history(claim,"DISPATCH_STARTED","IN_FLIGHT");return true;
    }

    /** Includes removed destinations and adapters; never filters solely by current route configuration. */
    @Transactional(timeout=5)
    public int recover(Set<String> supported) {
        String missing=supported.isEmpty()?"true":"destination_id || ':' || adapter_id || ':' || adapter_version NOT IN ("
            +String.join(",",Collections.nCopies(supported.size(),"?"))+")";
        String sql="""
            SELECT *, clock_timestamp() AS db_now, (cycle_deadline<=clock_timestamp()) AS deadline_expired,
                (attempts_reserved>=max_attempts) AS exhausted,
            """+missing+"""
                 AS missing_configuration
            FROM relay.deliveries WHERE status IN ('PENDING','RETRY_WAIT','IN_FLIGHT') AND (
                cycle_deadline<=clock_timestamp()
                OR (status='IN_FLIGHT' AND lease_until<=clock_timestamp())
                OR (status<>'IN_FLIGHT' AND attempts_reserved>=max_attempts)
                OR (
            """+missing+"""
                AND (status<>'IN_FLIGHT' OR lease_until<=clock_timestamp())))
            ORDER BY cycle_deadline,id FOR UPDATE SKIP LOCKED LIMIT 100
            """;
        var args=new ArrayList<Object>(supported); args.addAll(supported);
        var rows=jdbc.query(sql,(rs,n)->new Recovery(rs.getObject("id",UUID.class),rs.getObject("claim_token",UUID.class),
                rs.getInt("cycle"),rs.getBoolean("deadline_expired"),rs.getBoolean("exhausted"),
                rs.getBoolean("missing_configuration"),rs.getInt("attempts_reserved"),rs.getInt("max_attempts"),
                rs.getTimestamp("db_now").toInstant(),rs.getTimestamp("cycle_deadline").toInstant(),rs.getString("destination_id")),args.toArray());
        for(var row:rows) {
            String reason=row.deadline()?"CYCLE_EXPIRED":row.missing()?"CONFIGURATION_ERROR":row.exhausted()?"ATTEMPTS_EXHAUSTED":"LEASE_EXPIRED";
            String status=row.deadline()||row.missing()||row.exhausted()?"DEAD_LETTER":"PENDING";
            int unfinished=row.token()==null?0:jdbc.update("""
                UPDATE relay.delivery_attempts SET outcome='UNKNOWN',finished_at=clock_timestamp()
                WHERE id=? AND outcome='RESERVED'
                """,row.token());
            java.time.Instant due=row.now();
            if(unfinished>0 && "PENDING".equals(status)) {
                var decision=retry.decide("UNKNOWN",row.reserved(),row.maximum(),row.now(),row.deadlineAt(),null);
                status=decision.status();due=decision.due();
                if("DEAD_LETTER".equals(status)) reason=decision.reason();
            }
            jdbc.update("""
                UPDATE relay.deliveries SET status=?,claim_token=NULL,lease_until=NULL,last_outcome=?,last_http_status=NULL,
                    next_attempt_at=GREATEST(next_attempt_at,?)
                WHERE id=?
                """,status,reason,java.sql.Timestamp.from(due),row.id());
            jdbc.update("INSERT INTO relay.delivery_history(delivery_id,cycle,claim_token,kind,status) VALUES (?,?,?,?,?)",
                row.id(),row.cycle(),row.token(),reason,status);
            telemetry.transition(row.id(),row.token(),row.cycle(),row.destination(),reason,status);
        }
        return rows.size();
    }

    private void history(Claim claim,String kind,String status) {
        jdbc.update("INSERT INTO relay.delivery_history(delivery_id,cycle,claim_token,kind,status) VALUES (?,?,?,?,?)",
            claim.id(),claim.cycle(),claim.token(),kind,status);
        telemetry.transition(claim.id(),claim.token(),claim.cycle(),claim.destination(),kind,status);
    }
    private Claim readClaim(ResultSet rs,int row) throws SQLException {
        Map<String,String> headers=new LinkedHashMap<>();
        json.readTree(rs.getString("request_headers")).properties().forEach(e->headers.put(e.getKey(),e.getValue().asString()));
        return new Claim(rs.getObject("id",UUID.class),rs.getObject("claim_token",UUID.class),rs.getInt("cycle"),
            rs.getString("destination_id"),rs.getString("adapter_id")+":"+rs.getString("adapter_version"),
            new PreparedRequest(rs.getString("request_method"),rs.getString("request_path"),rs.getString("request_content_type"),headers,rs.getBytes("request_body")),rs.getObject("event_id",UUID.class),
            rs.getString("cycle_trace_parent"),rs.getString("cycle_trace_state"),rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("next_attempt_at").toInstant());
    }
    public record Claim(UUID id,UUID token,int cycle,String destination,String adapter,PreparedRequest request,
                        UUID eventId,String traceParent,String traceState,java.time.Instant createdAt,java.time.Instant dueAt) {
        public Claim(UUID id,UUID token,int cycle,String destination,String adapter,PreparedRequest request) {
            this(id,token,cycle,destination,adapter,request,null,null,null,null,null);
        }
    }
    private record Recovery(UUID id,UUID token,int cycle,boolean deadline,boolean exhausted,boolean missing,int reserved,int maximum,java.time.Instant now,java.time.Instant deadlineAt,String destination) {}
}
