package org.relay.app.intake;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class EventController {
    public static final int MAX_EVENT_BYTES = 256 * 1024;
    private final EventIntakeService intake;
    private final EventStore store;

    public EventController(EventIntakeService intake, EventStore store) {
        this.intake = intake;
        this.store = store;
    }

    @PostMapping(path = "/api/v1/events", consumes = "application/cloudevents+json", produces = "application/json")
    public ResponseEntity<EventViews.Receipt> accept(HttpServletRequest request) throws IOException {
        var type = MediaType.parseMediaType(request.getContentType());
        if ((type.getCharset() != null && !StandardCharsets.UTF_8.equals(type.getCharset()))
                || (request.getHeader("Content-Encoding") != null
                    && !"identity".equalsIgnoreCase(request.getHeader("Content-Encoding")))) {
            throw new ApiException(415, "UNSUPPORTED_MEDIA_TYPE", "Use uncompressed UTF-8 structured CloudEvents JSON");
        }
        if (request.getContentLengthLong() > MAX_EVENT_BYTES) throw oversized();
        // Enforce the bound for chunked/unknown-length requests too; never read an unbounded body.
        byte[] body = request.getInputStream().readNBytes(MAX_EVENT_BYTES + 1);
        if (body.length > MAX_EVENT_BYTES) throw oversized();
        var receipt = intake.accept(body);
        return ResponseEntity.status(receipt.duplicate() ? 200 : 202)
                .location(URI.create("/api/v1/events/" + receipt.eventId()))
                .cacheControl(CacheControl.noStore()).body(receipt);
    }

    @GetMapping("/api/v1/events/{id}")
    public ResponseEntity<EventViews.Receipt> event(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.receipt(uuid(id), false));
    }

    @GetMapping("/api/v1/events")
    public ResponseEntity<EventViews.EventPage> events(@RequestParam(defaultValue = "20") int limit,
                                                     @RequestParam(defaultValue = "0") int offset,
            @RequestParam(required=false) String q, @RequestParam(required=false) String status) {
        if (limit < 1 || limit > 100 || offset < 0 || offset > 10000) {
            throw new ApiException(400, "INVALID_QUERY", "limit must be 1–100 and offset must be 0–10000");
        }
        if(q!=null && (q.length()>128 || q.chars().anyMatch(Character::isISOControl)))
            throw new ApiException(400,"INVALID_QUERY","Search must be at most 128 characters without control characters");
        if(status!=null && !java.util.Set.of("PENDING","PROCESSING","DELIVERED","FAILED").contains(status))
            throw new ApiException(400,"INVALID_QUERY","Unknown event status");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.list(limit, offset, q, status));
    }

    @GetMapping("/api/v1/deliveries/{id}")
    public ResponseEntity<EventViews.DeliveryDetail> delivery(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.delivery(uuid(id)));
    }

    @GetMapping("/api/v1/deliveries/{id}/history")
    public ResponseEntity<?> history(@PathVariable String id,
            @RequestParam(defaultValue="100") int limit,
            @RequestParam(defaultValue="0") int attemptOffset,
            @RequestParam(defaultValue="0") int historyOffset,
            @RequestParam(defaultValue="0") int replayOffset) {
        if(limit<1 || limit>100 || attemptOffset<0 || historyOffset<0 || replayOffset<0)
            throw new ApiException(400,"INVALID_QUERY","limit must be 1–100; offsets must be nonnegative integers");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.history(uuid(id),limit,attemptOffset,historyOffset,replayOffset));
    }

    @GetMapping("/api/v1/deliveries")
    public ResponseEntity<?> deliveries(@RequestParam(defaultValue="20") int limit,
            @RequestParam(defaultValue="0") int offset, @RequestParam(required=false) String status,
            @RequestParam(required=false) String destinationId, @RequestParam(required=false) String eventId) {
        if(limit<1 || limit>100 || offset<0 || offset>10000)
            throw new ApiException(400,"INVALID_QUERY","limit must be 1–100 and offset must be 0–10000");
        if(status!=null && !java.util.Set.of("PENDING","IN_FLIGHT","RETRY_WAIT","DELIVERED","DEAD_LETTER").contains(status))
            throw new ApiException(400,"INVALID_QUERY","Unknown delivery status");
        if(destinationId!=null && !destinationId.matches("[A-Za-z0-9._:-]{1,128}"))
            throw new ApiException(400,"INVALID_QUERY","Invalid destinationId");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
            store.deliveries(limit,offset,status,destinationId,eventId==null?null:uuid(eventId)));
    }

    public static UUID uuid(String value) {
        try {
            var parsed = UUID.fromString(value);
            if (!parsed.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return parsed;
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "INVALID_ID", "Expected a canonical UUID receipt or delivery ID");
        }
    }

    private static ApiException oversized() {
        return new ApiException(413, "PAYLOAD_TOO_LARGE", "Event body must not exceed 262144 bytes");
    }
}
