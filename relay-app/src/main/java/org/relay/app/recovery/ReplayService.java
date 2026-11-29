package org.relay.app.recovery;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.relay.app.dispatch.RetryPolicy;
import org.relay.app.intake.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReplayService {
    private final JdbcTemplate jdbc;
    private final RetryPolicy retry;
    private final org.relay.app.observability.RelayTelemetry telemetry;
    public ReplayService(JdbcTemplate jdbc, RetryPolicy retry, org.relay.app.observability.RelayTelemetry telemetry) { this.jdbc=jdbc; this.retry=retry; this.telemetry=telemetry; }

    public record Receipt(UUID requestId, UUID deliveryId, int expectedCycle, int resultingCycle,
                          OffsetDateTime acceptedAt, OffsetDateTime cycleDeadline, int maxAttempts) {}
    public record Result(Receipt receipt, boolean duplicate) {}

    @Transactional(isolation=Isolation.READ_COMMITTED, timeout=5)
    public Result replay(UUID delivery, UUID request, int expectedCycle) {
        if(expectedCycle < 1 || expectedCycle == Integer.MAX_VALUE)
            throw new ApiException(400,"INVALID_REPLAY","expectedCycle must be 1–2147483646");
        // Resolve a committed operation before checking the delivery's current state.
        var existing=existing(delivery,request,expectedCycle);
        if(existing!=null) {telemetry.replayed(request,delivery,existing.resultingCycle(),true);return new Result(existing,true);}
        var rows=jdbc.queryForList("SELECT status,cycle FROM relay.deliveries WHERE id=? FOR UPDATE",delivery);
        if(rows.isEmpty()) throw new ApiException(404,"DELIVERY_NOT_FOUND","Delivery not found");
        // Another replay can commit while this transaction waits for the delivery lock.
        existing=existing(delivery,request,expectedCycle);
        if(existing!=null) {telemetry.replayed(request,delivery,existing.resultingCycle(),true);return new Result(existing,true);}
        var row=rows.getFirst();
        if(!"DEAD_LETTER".equals(row.get("status")) || ((Number)row.get("cycle")).intValue()!=expectedCycle)
            throw new ApiException(409,"REPLAY_NOT_ELIGIBLE","Replay requires DEAD_LETTER at the expected cycle; refresh delivery history");
        var original=jdbc.queryForMap("SELECT trace_parent,trace_state FROM relay.events WHERE id=(SELECT event_id FROM relay.deliveries WHERE id=?)",delivery);
        try(var trace=telemetry.replay((String)original.get("trace_parent"),(String)original.get("trace_state"),delivery,request)) {
        var inserted=jdbc.queryForList("""
            INSERT INTO relay.replay_operations(request_id,delivery_id,expected_cycle,resulting_cycle,cycle_deadline,max_attempts,trace_id)
            VALUES (?,?,?,?,clock_timestamp()+(? * interval '1 millisecond'),?,?)
            ON CONFLICT(request_id) DO NOTHING RETURNING request_id
            """,request,delivery,expectedCycle,expectedCycle+1,retry.cycleMs,retry.maxAttempts,org.relay.app.observability.RelayTelemetry.traceId());
        if(inserted.isEmpty()) {
            // Global request IDs also arbitrate simultaneous reuse on different deliveries.
            var winner=existing(delivery,request,expectedCycle);
            telemetry.replayed(request,delivery,winner.resultingCycle(),true);
            return new Result(winner,true);
        }
        var receipt=existing(delivery,request,expectedCycle);
        int changed=jdbc.update("""
            UPDATE relay.deliveries SET status='PENDING',cycle=?,attempts_reserved=0,max_attempts=?,
                cycle_deadline=?,next_attempt_at=clock_timestamp(),claim_token=NULL,lease_until=NULL,
                last_outcome=NULL,last_http_status=NULL,cycle_trace_parent=?,cycle_trace_state=?
            WHERE id=? AND status='DEAD_LETTER' AND cycle=?
            """,receipt.resultingCycle(),receipt.maxAttempts(),receipt.cycleDeadline(),org.relay.app.observability.RelayTelemetry.carrier().get("traceparent"),
            org.relay.app.observability.RelayTelemetry.carrier().get("tracestate"),delivery,expectedCycle);
        if(changed!=1) throw new IllegalStateException("Locked replay transition lost ownership");
        jdbc.update("""
            INSERT INTO relay.delivery_history(delivery_id,cycle,kind,status,replay_request_id)
            VALUES (?,?,'REPLAY_ACCEPTED','PENDING',?)
            """,delivery,receipt.resultingCycle(),request);
        telemetry.replayed(request,delivery,receipt.resultingCycle(),false);
        return new Result(receipt,false);
        }
    }

    private Receipt existing(UUID delivery, UUID request, int expectedCycle) {
        var rows=jdbc.query("SELECT * FROM relay.replay_operations WHERE request_id=?",(rs,n)->new Receipt(
            rs.getObject("request_id",UUID.class),rs.getObject("delivery_id",UUID.class),rs.getInt("expected_cycle"),
            rs.getInt("resulting_cycle"),rs.getObject("accepted_at",OffsetDateTime.class),
            rs.getObject("cycle_deadline",OffsetDateTime.class),rs.getInt("max_attempts")),request);
        if(rows.isEmpty()) return null;
        var receipt=rows.getFirst();
        if(!receipt.deliveryId().equals(delivery) || receipt.expectedCycle()!=expectedCycle)
            throw new ApiException(409,"REPLAY_ID_CONFLICT","requestId already identifies a replay with different parameters");
        return receipt;
    }
}
