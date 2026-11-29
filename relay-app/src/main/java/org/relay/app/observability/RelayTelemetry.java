package org.relay.app.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.relay.app.dispatch.DeliveryLedger.Claim;
import org.relay.app.intake.ParsedEvent;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

/** No exporter calls on the delivery path: the SDK's bounded batch processor exports asynchronously. */
@Component
public class RelayTelemetry {
    private final Tracer tracer;
    private final MeterRegistry meters;
    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger(RelayTelemetry.class);
    private static final TextMapGetter<Map<String,String>> GETTER=new TextMapGetter<>() {
        public Iterable<String> keys(Map<String,String> carrier) {return carrier.keySet();}
        public String get(Map<String,String> carrier,String key) {return carrier.get(key);}
    };
    public RelayTelemetry(OpenTelemetry otel,MeterRegistry meters) {tracer=otel.getTracer("org.relay.engine");this.meters=meters;}
    public static String destination(String value) {return Set.of("inventory","notifications").contains(value)?value:"other";}
    public static Context context(String parent,String state) {
        var carrier=new HashMap<String,String>();
        if(parent!=null) carrier.put("traceparent",parent);
        if(state!=null) carrier.put("tracestate",state);
        return W3CTraceContextPropagator.getInstance().extract(Context.root(),carrier,GETTER);
    }
    public static Map<String,String> carrier() {
        Map<String,String> result=new HashMap<>();
        W3CTraceContextPropagator.getInstance().inject(Context.current(),result,Map::put);
        return result;
    }
    public static String traceId() {var c=Span.current().getSpanContext();return c.isValid()?c.getTraceId():null;}
    public static String spanId() {var c=Span.current().getSpanContext();return c.isValid()?c.getSpanId():null;}
    public Handle intake(ParsedEvent event) {
        var builder=tracer.spanBuilder("relay.accept");
        var envelope=event.envelope();
        var parent=context(envelope.path("traceparent").asString(null),envelope.path("tracestate").asString(null));
        if(Span.fromContext(parent).getSpanContext().isValid()) builder.setParent(parent);
        return new Handle(builder.startSpan());
    }
    public Handle attempt(Claim claim) {
        var handle=new Handle(tracer.spanBuilder("relay.delivery.attempt")
            .setParent(context(claim.traceParent(),claim.traceState())).setSpanKind(SpanKind.CLIENT).startSpan());
        handle.span.setAttribute("relay.delivery.id",claim.id().toString()).setAttribute("relay.attempt.id",claim.token().toString())
            .setAttribute("relay.destination",destination(claim.destination())).setAttribute("relay.cycle",claim.cycle());
        if(claim.eventId()!=null) handle.span.setAttribute("relay.event.id",claim.eventId().toString());
        MDC.put("eventId",String.valueOf(claim.eventId()));MDC.put("deliveryId",claim.id().toString());
        MDC.put("attemptId",claim.token().toString());MDC.put("cycle",String.valueOf(claim.cycle()));
        return handle;
    }
    public Handle replay(String parent,String state,UUID delivery,UUID request) {
        var builder=tracer.spanBuilder("relay.replay");
        var original=Span.fromContext(context(parent,state)).getSpanContext();
        if(original.isValid()) builder.addLink(original);
        var handle=new Handle(builder.startSpan());
        handle.span.setAttribute("relay.delivery.id",delivery.toString()).setAttribute("relay.replay.request_id",request.toString());
        return handle;
    }
    public void inject(HttpRequest.Builder request) {
        // Trace headers vary per attempt; body, business headers and receiver key stay frozen.
        W3CTraceContextPropagator.getInstance().inject(Context.current(),request,(b,k,v)->b.setHeader(k,v));
    }
    public void accepted(UUID event,boolean duplicate) {
        count("relay.intake", "result",duplicate?"duplicate":"accepted");
        LOG.atInfo().addKeyValue("eventId",event).addKeyValue("duplicate",duplicate).log("Event receipt committed");
    }
    public void replayed(UUID request,UUID delivery,int cycle,boolean duplicate) {
        afterCommit(()->{
            count("relay.replays","result",duplicate?"duplicate":"accepted");
            LOG.atInfo().addKeyValue("requestId",request).addKeyValue("deliveryId",delivery).addKeyValue("cycle",cycle)
                .addKeyValue("duplicate",duplicate).log("Replay receipt committed");
        });
    }
    private static final Set<String> TRANSITIONS=Set.of("CLAIMED","RESERVED","DISPATCH_STARTED","COMPLETED","PERMANENT_FAILURE",
        "RETRY_SCHEDULED","CYCLE_EXPIRED","RETRY_EXCEEDS_DEADLINE","ATTEMPTS_EXHAUSTED","LEASE_EXPIRED","CONFIGURATION_ERROR",
        "CIRCUIT_OPEN","SHUTDOWN_DEFERRED");
    public void transition(UUID delivery,UUID attempt,int cycle,String dest,String kind,String status) {
        afterCommit(()->{
            count("relay.delivery.transitions","destination",destination(dest),"kind",TRANSITIONS.contains(kind)?kind:"OTHER","status",org.relay.app.operations.OverviewStore.STATES.contains(status)?status:"OTHER");
            var previous=MDC.getCopyOfContextMap();
            try {
                MDC.put("deliveryId",delivery.toString());MDC.put("cycle",String.valueOf(cycle));
                if(attempt!=null) MDC.put("attemptId",attempt.toString());else MDC.remove("attemptId");
                LOG.atInfo().addKeyValue("destination",destination(dest)).addKeyValue("transition",kind)
                    .addKeyValue("status",status).log("Delivery transition committed");
            } finally {MDC.clear();if(previous!=null) MDC.setContextMap(previous);}
        });
    }
    public void dispatched(String dest) {count("relay.dispatches","destination",destination(dest));}
    public void completed(Claim claim,String outcome,long elapsed,boolean committed) {
        String bounded=Set.of("ACKNOWLEDGED","RETRYABLE","TERMINAL","UNKNOWN","CONFIGURATION_ERROR").contains(outcome)?outcome:"UNKNOWN";
        safe(()->Timer.builder("relay.dispatch.duration").tags("destination",destination(claim.destination()),"outcome",bounded)
            .publishPercentileHistogram().serviceLevelObjectives(Duration.ofMillis(100),Duration.ofMillis(500),Duration.ofSeconds(2))
            .register(meters).record(elapsed,TimeUnit.NANOSECONDS));
        count("relay.attempt.results","destination",destination(claim.destination()),"outcome",bounded,"persisted",String.valueOf(committed));
        Span.current().setAttribute("relay.outcome",bounded).setAttribute("relay.outcome.persisted",committed);
        if(!"ACKNOWLEDGED".equals(outcome)) Span.current().setStatus(StatusCode.ERROR,bounded);
        if(committed && "ACKNOWLEDGED".equals(outcome) && claim.createdAt()!=null)
            duration("relay.delivery.latency",claim.destination(),Duration.between(claim.createdAt(),Instant.now()));
    }
    public void queueWait(Claim claim) {
        if(claim.dueAt()!=null) duration("relay.queue.wait",claim.destination(),Duration.between(claim.dueAt(),Instant.now()));
    }
    private void duration(String name,String dest,Duration duration) {
        safe(()->Timer.builder(name).tag("destination",destination(dest)).publishPercentileHistogram()
            .register(meters).record(duration.isNegative()?Duration.ZERO:duration));
    }
    public void count(String name,String... tags) {safe(()->meters.counter(name,tags).increment());}
    private static void safe(Runnable action) {
        try {action.run();} catch(RuntimeException failure) {LOG.warn("Telemetry update failed: {}",failure.getClass().getSimpleName());}
    }
    public static void afterCommit(Runnable action) {
        // Never let an observational callback turn a committed operation into an HTTP failure.
        if(TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                public void afterCommit() {safe(action);}
            });
        else safe(action);
    }
    public static final class Handle implements AutoCloseable {
        public final Span span;
        private final Scope scope;
        private final Map<String,String> previous=MDC.getCopyOfContextMap();
        Handle(Span span) {
            this.span=span;scope=span.makeCurrent();
            MDC.put("traceId",span.getSpanContext().getTraceId());MDC.put("spanId",span.getSpanContext().getSpanId());
        }
        public void close() {
            try {scope.close();span.end();} finally {MDC.clear();if(previous!=null) MDC.setContextMap(previous);}
        }
    }
}
