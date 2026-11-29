package org.relay.app.dispatch;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.relay.adapter.*;
import org.relay.app.transport.DeadlineHttpClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;
import io.github.resilience4j.circuitbreaker.*;

/** Local capacity is acquired before claiming; persistent ownership remains authoritative. */
@Component
@ConditionalOnProperty(name="relay.dispatch.enabled", havingValue="true")
public class DeliveryWorker implements SmartLifecycle {
    private final DeliveryLedger ledger;
    private final org.relay.app.observability.RelayTelemetry telemetry;
    private final Map<String,DeliveryAdapter> adapters=new HashMap<>();
    private final Map<String,Destination> destinations=new TreeMap<>();
    private final DeadlineHttpClient http;
    private final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
    private volatile boolean running;
    public DeliveryWorker(DeliveryLedger ledger,List<DeliveryAdapter> adapters,DeadlineHttpClient http,
            org.relay.app.observability.RelayTelemetry telemetry,io.micrometer.core.instrument.MeterRegistry meters,
            @Value("${relay.inventory-url}") String inventory,@Value("${relay.notifications-url}") String notifications,
            @Value("${relay.dispatch.concurrency-per-destination:2}") int concurrency,
            @Value("${relay.dispatch.breaker-open-ms:5000}") long openMs) {
        if(concurrency<1 || concurrency>8 || openMs<100 || openMs>60000) throw new IllegalArgumentException("Invalid dispatch limits");
        this.ledger=ledger;this.http=http;this.telemetry=telemetry;
        for(var adapter:adapters) if(this.adapters.putIfAbsent(adapter.id()+":"+adapter.version(),adapter)!=null)
            throw new IllegalArgumentException("Duplicate adapter");
        var config=CircuitBreakerConfig.custom().slidingWindowSize(4).minimumNumberOfCalls(4)
            .failureRateThreshold(50).waitDurationInOpenState(Duration.ofMillis(openMs))
            .permittedNumberOfCallsInHalfOpenState(1).build();
        destinations.put("inventory",new Destination(inventory,concurrency,CircuitBreaker.of("inventory",config)));
        destinations.put("notifications",new Destination(notifications,concurrency,CircuitBreaker.of("notifications",config)));
        destinations.forEach((id,d)-> {
            io.micrometer.core.instrument.Gauge.builder("relay.destination.inflight",d,v->v.limit-v.slots.availablePermits()).tag("destination",id).register(meters);
            io.micrometer.core.instrument.Gauge.builder("relay.destination.capacity",d,v->v.limit).tag("destination",id).register(meters);
            for(var state:CircuitBreaker.State.values()) io.micrometer.core.instrument.Gauge.builder("relay.destination.circuit",d,v->v.breaker.getState()==state?1:0)
                .tags("destination",id,"state",state.name()).register(meters);
            io.micrometer.core.instrument.FunctionCounter.builder("relay.capacity.deferrals",d,v->v.capacityDeferrals.sum()).tag("destination",id).register(meters);
            io.micrometer.core.instrument.FunctionCounter.builder("relay.dispatch.timeouts",d,v->v.timeouts.sum()).tag("destination",id).register(meters);
        });
    }
    @Scheduled(fixedDelayString="${relay.dispatch.poll-ms:250}")
    public synchronized void tick() {
        if(!running) return;
        Set<String> supported=new HashSet<>();
        destinations.keySet().forEach(d->adapters.keySet().forEach(a->supported.add(d+":"+a)));
        ledger.recover(supported); // Deadlines remain active even when every breaker is open.
        destinations.forEach((id,destination)-> {
            for(int i=0;i<destination.limit;i++) {
                if(!destination.slots.tryAcquire()) {destination.capacityDeferrals.increment();break;}
                try {executor.submit(()->runOne(id,destination));}
                catch(RejectedExecutionException shutdown) {destination.slots.release();}
            }
        });
    }
    private void runOne(String id,Destination destination) {
        try {
            if(!running) return;
            var claim=ledger.claim(id);
            if(claim.isEmpty()) return;
            var work=claim.get();
            var breaker=destination.breaker;
            if(!breaker.tryAcquirePermission()) {
                if(ledger.defer(work,"CIRCUIT_OPEN",1000)) destination.circuitDeferrals.increment();
                return;
            }
            boolean permission=true;
            try(var trace=telemetry.attempt(work)) {
                if(!running) {ledger.defer(work,"SHUTDOWN_DEFERRED",250);return;}
                if(!ledger.reserve(work)) return;
                telemetry.queueWait(work);
                if(!ledger.dispatchStarted(work)) return;
                var adapter=adapters.get(work.adapter());
                String outcome="CONFIGURATION_ERROR";Integer code=null;
                AtomicReference<String> retryAfter=new AtomicReference<>();
                long start=System.nanoTime();
                if(adapter!=null) {
                    try {
                        var result=adapter.deliver(work.request(),request->{
                            if(request!=work.request()) throw new IllegalArgumentException("Adapter must send the frozen request");
                            var builder=HttpRequest.newBuilder(URI.create(destination.url).resolve(request.path()))
                                .timeout(Duration.ofSeconds(2)).header("Content-Type",request.contentType());
                            request.headers().forEach((k,v)->{if(!Set.of("traceparent","tracestate","baggage").contains(k.toLowerCase(Locale.ROOT))) builder.header(k,v);});
                            telemetry.inject(builder);
                            destination.dispatches.increment();telemetry.dispatched(id);
                            var response=http.send(builder.method(request.method(),HttpRequest.BodyPublishers.ofByteArray(request.body())).build(),Duration.ofSeconds(2));
                            retryAfter.set(response.headers().firstValue("Retry-After").orElse(null));
                            return response.statusCode();
                        });
                        outcome=result.outcome().name();code=result.httpStatus();
                    } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();outcome="UNKNOWN";}
                      catch(java.net.http.HttpTimeoutException timeout) {destination.timeouts.increment();outcome="UNKNOWN";}
                      catch(Exception unknown) {outcome="UNKNOWN";}
                }
                long elapsed=System.nanoTime()-start;
                if("UNKNOWN".equals(outcome) || (code!=null && (code>=500 || code==408)))
                    breaker.onError(elapsed,TimeUnit.NANOSECONDS,new java.io.IOException("Downstream failure"));
                else if("ACKNOWLEDGED".equals(outcome)) breaker.onSuccess(elapsed,TimeUnit.NANOSECONDS);
                else breaker.releasePermission(); // Validation, redirects and throttling are not breaker failures.
                permission=false;
                boolean committed=ledger.complete(work,outcome,code,retryAfter.get());
                telemetry.completed(work,outcome,elapsed,committed);
            } finally {if(permission) breaker.releasePermission();}
        } catch(RuntimeException failed) {
            org.slf4j.LoggerFactory.getLogger(DeliveryWorker.class).warn("Worker operation failed for {}: {}",id,failed.getClass().getSimpleName());
            // If persistence was uncertain, recovery owns the expired lease; do not dispatch again here.
        } finally {destination.slots.release();}
    }
    public List<Map<String,Object>> snapshot() {
        return destinations.entrySet().stream().map(e->{var d=e.getValue();Map<String,Object> view=new LinkedHashMap<>();
            view.put("destinationId",e.getKey());view.put("circuitState",d.breaker.getState().name());
            view.put("inFlight",d.limit-d.slots.availablePermits());view.put("capacity",d.limit);
            view.put("dispatches",d.dispatches.sum());view.put("timeouts",d.timeouts.sum());
            view.put("circuitDeferrals",d.circuitDeferrals.sum());view.put("capacityDeferrals",d.capacityDeferrals.sum());return view;
        }).toList();
    }
    public synchronized void start() {running=true;}
    public boolean isRunning() {return running;}
    public int getPhase() {return Integer.MAX_VALUE;}
    public void stop() {
        synchronized(this) {running=false;executor.shutdown();}
        try {if(!executor.awaitTermination(8,TimeUnit.SECONDS)) executor.shutdownNow();}
        catch(InterruptedException e) {executor.shutdownNow();Thread.currentThread().interrupt();}
    }
    public void stop(Runnable callback) {stop();callback.run();}
    private static class Destination {
        final String url;final int limit;final Semaphore slots;final CircuitBreaker breaker;
        final LongAdder dispatches=new LongAdder(),timeouts=new LongAdder(),circuitDeferrals=new LongAdder(),capacityDeferrals=new LongAdder();
        Destination(String url,int limit,CircuitBreaker breaker) {this.url=url;this.limit=limit;this.slots=new Semaphore(limit);this.breaker=breaker;}
    }
}

@Configuration(proxyBeanMethods=false)
@EnableScheduling
class DeliveryConfiguration {
    @Bean DeliveryAdapter inventoryDeliveryAdapter() {return new HttpDeliveryAdapter("inventory-rest");}
    @Bean DeliveryAdapter webhookDeliveryAdapter() {return new HttpDeliveryAdapter("json-webhook");}
}
