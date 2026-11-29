package org.relay.app.observability;

import io.micrometer.core.instrument.*;
import java.util.*;
import org.relay.app.operations.OverviewStore;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Scrapes never query PostgreSQL. Failed refreshes publish unavailable/NaN, never fabricated zeroes. */
@Component
public class LedgerMetrics {
    private final OverviewStore store;
    private volatile Snapshot snapshot=new Snapshot(false,0,Map.of(),Map.of(),Map.of());
    private record Snapshot(boolean available,double observedAt,Map<String,Long> totals,Map<String,Long> counts,Map<String,Double> ages) {}
    public LedgerMetrics(OverviewStore store,MeterRegistry registry) {
        this.store=store;
        Gauge.builder("relay.ledger.available",this,m->m.snapshot.available()?1:0).register(registry);
        Gauge.builder("relay.ledger.observed.timestamp",this,m->m.snapshot.observedAt()).register(registry);
        for(String total:List.of("events","deliveries","attempts","replays"))
            Gauge.builder("relay.ledger.records",this,m->m.snapshot.available()?m.snapshot.totals().getOrDefault(total,0L):Double.NaN).tag("record",total).register(registry);
        for(String dest:List.of("inventory","notifications","other")) {
            for(String status:OverviewStore.STATES)
                Gauge.builder("relay.deliveries",this,m->m.snapshot.available()?m.snapshot.counts().getOrDefault(dest+":"+status,0L):Double.NaN)
                    .tags("destination",dest,"status",status).register(registry);
            Gauge.builder("relay.queue.oldest.age",this,m->m.snapshot.available()?m.snapshot.ages().getOrDefault(dest,0d):Double.NaN)
                .baseUnit("seconds").tag("destination",dest).register(registry);
        }
    }
    @Scheduled(fixedDelayString="${relay.observability.refresh-ms:5000}")
    public void refresh() {
        try {
            var view=store.read();var counts=new HashMap<String,Long>();var ages=new HashMap<String,Double>();
            for(var d:view.destinations()) {
                String dest=RelayTelemetry.destination(d.destinationId());
                d.states().forEach((s,n)->counts.merge(dest+":"+s,n,Long::sum));ages.merge(dest,d.oldestActiveAgeSeconds(),Math::max);
            }
            snapshot=new Snapshot(true,view.observedAt().toInstant().toEpochMilli()/1000d,
                Map.of("events",view.eventCount(),"deliveries",view.deliveryCount(),"attempts",view.attemptCount(),"replays",view.replayCount()),counts,ages);
        } catch(RuntimeException unavailable) {var old=snapshot;snapshot=new Snapshot(false,old.observedAt(),old.totals(),old.counts(),old.ages());}
    }
}
