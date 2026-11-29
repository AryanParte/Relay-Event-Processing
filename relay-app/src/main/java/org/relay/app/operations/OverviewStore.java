package org.relay.app.operations;

import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;

@Repository
public class OverviewStore {
    public static final List<String> STATES=List.of("PENDING","IN_FLIGHT","RETRY_WAIT","DELIVERED","DEAD_LETTER");
    private final JdbcTemplate jdbc;
    public OverviewStore(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Destination(String destinationId,Map<String,Long> states,long activeCount,double oldestActiveAgeSeconds) {}
    public record Overview(OffsetDateTime observedAt,long eventCount,long deliveryCount,long attemptCount,long replayCount,
                           long activeCount,long deadLetterCount,double oldestActiveAgeSeconds,Map<String,Long> states,List<Destination> destinations) {}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=5)
    public Overview read() {
        var totals=jdbc.queryForMap("""
            SELECT transaction_timestamp() AS observed_at,(SELECT count(*) FROM relay.events) AS events,
                (SELECT count(*) FROM relay.delivery_attempts) AS attempts,(SELECT count(*) FROM relay.replay_operations) AS replays
            """);
        var rows=jdbc.queryForList("""
            SELECT destination_id,status,count(*) AS amount,
                GREATEST(0,EXTRACT(EPOCH FROM transaction_timestamp()-min(created_at)))::double precision AS age
            FROM relay.deliveries GROUP BY destination_id,status ORDER BY destination_id,status
            """);
        var grouped=new TreeMap<String,Map<String,Long>>();var ages=new HashMap<String,Double>();
        var states=emptyStates();long count=0;
        for(var row:rows) {
            String dest=(String)row.get("destination_id"),state=(String)row.get("status");long n=((Number)row.get("amount")).longValue();
            grouped.computeIfAbsent(dest,k->emptyStates()).put(state,n);states.merge(state,n,Long::sum);count+=n;
            if(active(state)) ages.merge(dest,((Number)row.get("age")).doubleValue(),Math::max);
        }
        var destinations=grouped.entrySet().stream().map(e->new Destination(e.getKey(),e.getValue(),activeCount(e.getValue()),ages.getOrDefault(e.getKey(),0d))).toList();
        return new Overview(((java.sql.Timestamp)totals.get("observed_at")).toInstant().atOffset(java.time.ZoneOffset.UTC),
            ((Number)totals.get("events")).longValue(),count,((Number)totals.get("attempts")).longValue(),((Number)totals.get("replays")).longValue(),
            activeCount(states),states.get("DEAD_LETTER"),ages.values().stream().mapToDouble(Double::doubleValue).max().orElse(0),states,destinations);
    }
    private static Map<String,Long> emptyStates() {var m=new LinkedHashMap<String,Long>();STATES.forEach(s->m.put(s,0L));return m;}
    private static boolean active(String s) {return Set.of("PENDING","IN_FLIGHT","RETRY_WAIT").contains(s);}
    private static long activeCount(Map<String,Long> states) {return states.entrySet().stream().filter(e->active(e.getKey())).mapToLong(Map.Entry::getValue).sum();}
}
