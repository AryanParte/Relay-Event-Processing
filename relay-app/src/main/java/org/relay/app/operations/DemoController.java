package org.relay.app.operations;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.relay.app.intake.ApiException;
import org.relay.app.transport.DeadlineHttpClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

/** Only configured receivers are reachable. Disabled unless explicitly enabled locally. */
@RestController
public class DemoController {
    public enum Mode { HEALTHY, UNAVAILABLE, TIMEOUT_BEFORE_COMMIT, COMMIT_THEN_TIMEOUT }
    private final boolean enabled;
    private final Map<String,URI> destinations;
    private final DeadlineHttpClient http;
    private final JsonMapper json;
    public DemoController(@Value("${relay.demo.controls-enabled:false}") boolean enabled,
            @Value("${relay.inventory-url}") URI inventory,@Value("${relay.notifications-url}") URI notifications,
            DeadlineHttpClient http,JsonMapper json) {
        this.enabled=enabled;this.destinations=Map.of("inventory",inventory,"notifications",notifications);this.http=http;this.json=json;
    }
    @GetMapping("/api/v1/demo")
    public ResponseEntity<?> status() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("enabled",enabled,
            "destinations",enabled?List.of(read("inventory"),read("notifications")):List.of()));
    }
    @PutMapping("/api/v1/demo/destinations/{id}/mode")
    public ResponseEntity<?> set(@PathVariable String id,@RequestParam Mode value) {
        if(!enabled) throw new ApiException(404,"DEMO_DISABLED","Local controls are disabled");
        if(!destinations.containsKey(id)) throw new ApiException(404,"DESTINATION_NOT_FOUND","Unknown local receiver");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(exchange(id,value));
    }
    private Object read(String id) {
        try {return exchange(id,null);}
        catch(ApiException e) {return Map.of("destinationId",id,"reachable",false,"message","Receiver controls unavailable; mode unknown");}
    }
    private Object exchange(String id,Mode mode) {
        try {
            var request=HttpRequest.newBuilder(destinations.get(id).resolve("/api/v1/demo/mode"+(mode==null?"":"?value="+mode.name())));
            if(mode==null) request.GET();else request.PUT(HttpRequest.BodyPublishers.noBody());
            var response=http.send(request.build(),Duration.ofSeconds(2));
            if(response.statusCode()!=200) throw new IllegalStateException();
            var body=json.readTree(response.body());
            if(!id.equals(body.path("destinationId").asString()) || !body.path("mode").isString()
                    || !java.util.Set.of("HEALTHY","UNAVAILABLE","TIMEOUT_BEFORE_COMMIT","COMMIT_THEN_TIMEOUT").contains(body.path("mode").asString())) throw new IllegalStateException();
            for(String field:List.of("receivedRequests","rejectedRequests","effectCount"))
                if(!body.path(field).isIntegralNumber() || body.path(field).asLong()<0) throw new IllegalStateException();
            return Map.of("destinationId",id,"reachable",true,"mode",body.path("mode").asString(),
                "receivedRequests",body.path("receivedRequests").asLong(),"rejectedRequests",body.path("rejectedRequests").asLong(),"effectCount",body.path("effectCount").asLong());
        } catch(InterruptedException e) {Thread.currentThread().interrupt();throw unavailable();}
        catch(Exception e) {throw unavailable();}
    }
    private static ApiException unavailable() {return new ApiException(502,"DEMO_UNAVAILABLE","Receiver control response unavailable. Refresh or retry the same mode; it may already have changed.");}
}
