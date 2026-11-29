package org.relay.demo;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Local fault switch: bounded failures around the receiver transaction, never Relay ledger mutation. */
@RestController
public class DemoControls {
    public enum Mode { HEALTHY, UNAVAILABLE, TIMEOUT_BEFORE_COMMIT, COMMIT_THEN_TIMEOUT }
    private final DemoServiceProperties properties;
    private final ReceiverStore store;
    private final AtomicReference<Mode> mode=new AtomicReference<>(Mode.HEALTHY);
    private final AtomicLong requests=new AtomicLong(), rejected=new AtomicLong();
    public DemoControls(DemoServiceProperties properties,ReceiverStore store) {this.properties=properties;this.store=store;}
    public Mode beforeDelivery() {
        Mode selected=mode.get();
        requests.incrementAndGet();
        if(selected==Mode.UNAVAILABLE) {
            rejected.incrementAndGet();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Local simulated unavailability");
        }
        if(selected==Mode.TIMEOUT_BEFORE_COMMIT) {
            rejected.incrementAndGet();delay();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Local timeout before commit");
        }
        return selected;
    }
    // Fixed bounded delay exceeds Relay's two-second deadline. No DB transaction is held.
    private static void delay() {
        try {Thread.sleep(3000);}
        catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Fault delay interrupted");
        }
    }
    public void afterCommit(Mode selected,boolean inserted) {
        // The transaction winner alone delays: duplicate requests return the persisted result promptly.
        if(selected==Mode.COMMIT_THEN_TIMEOUT && inserted) delay();
    }
    private void requireEnabled() {
        if(!properties.controlsEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    @GetMapping("/api/v1/demo/mode")
    public ResponseEntity<Snapshot> snapshot() {
        requireEnabled();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Snapshot(properties.role().value(),mode.get(),requests.get(),rejected.get(),store.effectCount()));
    }
    @PutMapping("/api/v1/demo/mode")
    public ResponseEntity<Snapshot> set(@RequestParam Mode value) {
        requireEnabled();mode.set(value);return snapshot();
    }
    public record Snapshot(String destinationId,Mode mode,long receivedRequests,long rejectedRequests,long effectCount) {}
}
