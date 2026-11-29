package org.relay.demo;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Local fault switch: rejects before the inbox/effect transaction. No ledger mutation. */
@RestController
public class DemoControls {
    public enum Mode { HEALTHY, UNAVAILABLE }
    private final DemoServiceProperties properties;
    private final ReceiverStore store;
    private final AtomicReference<Mode> mode=new AtomicReference<>(Mode.HEALTHY);
    private final AtomicLong requests=new AtomicLong(), rejected=new AtomicLong();
    public DemoControls(DemoServiceProperties properties,ReceiverStore store) {this.properties=properties;this.store=store;}
    public void beforeDelivery() {
        requests.incrementAndGet();
        if(mode.get()==Mode.UNAVAILABLE) {
            rejected.incrementAndGet();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Local simulated unavailability");
        }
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
