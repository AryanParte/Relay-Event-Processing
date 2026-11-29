package org.relay.app.intake;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class OrderWebhookController {
    private final EventIntakeService intake;
    private final JsonMapper json;
    public OrderWebhookController(EventIntakeService intake,JsonMapper json) {this.intake=intake;this.json=json;}
    @PostMapping(path="/webhooks/orders",consumes="application/json")
    public ResponseEntity<?> accept(HttpServletRequest request) throws Exception {
        String id=request.getHeader("X-Order-Event-Id");
        if(id==null || !id.matches("[A-Za-z0-9._:-]{1,128}")) throw new ApiException(400,"INVALID_ID","Supply a stable X-Order-Event-Id");
        if(request.getHeader("Content-Encoding")!=null) throw new ApiException(415,"UNSUPPORTED_MEDIA_TYPE","Use uncompressed UTF-8 JSON");
        var media=MediaType.parseMediaType(request.getContentType());
        if(media.getCharset()!=null && !media.getCharset().equals(StandardCharsets.UTF_8)) throw new ApiException(415,"UNSUPPORTED_MEDIA_TYPE","Use UTF-8 JSON");
        byte[] body=request.getInputStream().readNBytes(262145);
        if(body.length>262144) throw new ApiException(413,"PAYLOAD_TOO_LARGE","Body exceeds 262144 bytes");
        // Wrap the original bytes, leaving strict decoding/parsing to the canonical intake parser.
        String prefix="{\"specversion\":\"1.0\",\"source\":\"urn:relay:webhooks:orders\",\"id\":"+json.writeValueAsString(id)
            +",\"type\":\"dev.relay.order.created.v1\",\"datacontenttype\":\"application/json\",\"dataschema\":\"urn:relay:schema:order-created:1\",\"data\":";
        var buffer=new java.io.ByteArrayOutputStream(); buffer.write(prefix.getBytes(StandardCharsets.UTF_8));buffer.write(body);buffer.write('}');
        var receipt=intake.accept(buffer.toByteArray());
        return ResponseEntity.status(receipt.duplicate()?200:202).location(URI.create("/api/v1/events/"+receipt.eventId())).cacheControl(CacheControl.noStore()).body(receipt);
    }
}
