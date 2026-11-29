package org.relay.app.dispatch;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
@RestController
public class DestinationController {
    private final ObjectProvider<DeliveryWorker> worker;
    public DestinationController(ObjectProvider<DeliveryWorker> worker) {this.worker=worker;}
    @GetMapping("/api/v1/destinations") public ResponseEntity<?> destinations() {
        var active=worker.getIfAvailable();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(java.util.Map.of(
            "enabled",active!=null && active.isRunning(),"destinations",active==null?java.util.List.of():active.snapshot()));
    }
}
