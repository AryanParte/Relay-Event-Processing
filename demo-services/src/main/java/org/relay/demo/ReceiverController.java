package org.relay.demo;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.*;
import java.nio.charset.*;
import java.security.MessageDigest;
import com.networknt.schema.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class ReceiverController {
    private final ReceiverStore store;
    private final DemoControls controls;
    private final io.opentelemetry.api.trace.Tracer tracer;
    private final String path,contentType;
    private final Schema schema;
    private final JsonMapper json=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    public ReceiverController(ReceiverStore store,DemoControls controls,DemoServiceProperties properties,io.opentelemetry.api.OpenTelemetry otel) throws Exception {
        tracer=otel.getTracer("org.relay.receiver");
        this.store=store;this.controls=controls;
        boolean inventory=properties.role()==DemoServiceProperties.Role.INVENTORY;
        path=inventory?"/api/v1/reservations":"/api/v1/notifications";
        contentType=inventory?"application/json":"application/cloudevents+json";
        try(var input=new ClassPathResource("schemas/"+(inventory?"inventory-reservation-v1.json":"notification-v1.json")).getInputStream()) {
            schema=SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(json.readTree(input));
        }
    }
    @PostMapping({"/api/v1/reservations","/api/v1/notifications"})
    public ResponseEntity<?> accept(HttpServletRequest request) throws Exception {
        if(!request.getRequestURI().equals(path)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String key=request.getHeader("Idempotency-Key");
        if(key==null || !key.matches("[A-Za-z0-9._:-]{1,256}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid Idempotency-Key");
        MediaType media;
        try {media=MediaType.parseMediaType(request.getContentType());}
        catch(Exception e) {throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);}
        if(!media.isCompatibleWith(MediaType.parseMediaType(contentType)) ||
            (media.getCharset()!=null && !media.getCharset().equals(StandardCharsets.UTF_8)) || request.getHeader("Content-Encoding")!=null)
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        byte[] bytes=request.getInputStream().readNBytes(262145);
        if(bytes.length>262144) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        String payload;
        try {
            payload=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            if(payload.contains("\\u0000")) throw new IllegalArgumentException();
            var parsed=json.readTree(payload);
            validateStrings(parsed);
            if(!schema.validate(parsed).isEmpty()) throw new IllegalArgumentException();
        } catch(Exception e) {throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Invalid receiver payload");}
        var mode=controls.beforeDelivery();
        // Fingerprint exact body bytes; Relay freezes these across all attempts.
        var digest=MessageDigest.getInstance("SHA-256");
        digest.update(path.getBytes(StandardCharsets.UTF_8)); digest.update((byte)0); digest.update(bytes);
        var span=tracer.spanBuilder("relay.receiver.accept").startSpan();
        try(var scope=span.makeCurrent()) {
            span.setAttribute("relay.idempotency_key",key);
            var accepted=store.accept(key,digest.digest(),payload); // Transaction proxy commits before any response fault.
            var result=accepted.result();
            span.setAttribute("relay.effect.id",result.path("effectId").asString());
            var previous=org.slf4j.MDC.getCopyOfContextMap();
            try {
                org.slf4j.MDC.put("traceId",span.getSpanContext().getTraceId());org.slf4j.MDC.put("spanId",span.getSpanContext().getSpanId());
                org.slf4j.LoggerFactory.getLogger(ReceiverController.class).atInfo()
                    .addKeyValue("idempotencyKey",key).addKeyValue("effectId",result.path("effectId").asString()).log("Receiver committed or deduplicated result");
            } finally {org.slf4j.MDC.clear();if(previous!=null) org.slf4j.MDC.setContextMap(previous);}
            controls.afterCommit(mode,accepted.inserted());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
        } catch(RuntimeException error) {
            span.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR,error.getClass().getSimpleName());throw error;
        } finally {span.end();}
    }
    private static void validateStrings(tools.jackson.databind.JsonNode node) {
        if(node.isString()) {
            String value=node.asString();
            for(int i=0;i<value.length();i++) {
                char c=value.charAt(i);
                if(c==0 || Character.isLowSurrogate(c)) throw new IllegalArgumentException();
                if(Character.isHighSurrogate(c) && (++i>=value.length() || !Character.isLowSurrogate(value.charAt(i)))) throw new IllegalArgumentException();
            }
        } else if((node.isObject() || node.isArray())) { for(var child:node) validateStrings(child); }
    }
    @GetMapping("/api/v1/effects") public Object effects() {return store.effects();}
}
