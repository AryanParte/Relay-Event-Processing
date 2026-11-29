package org.relay.app.operations;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
@RestController
public class OverviewController {
    private final OverviewStore store;
    public OverviewController(OverviewStore store) {this.store=store;}
    @GetMapping("/api/v1/overview")
    public ResponseEntity<OverviewStore.Overview> overview() {return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.read());}
}
