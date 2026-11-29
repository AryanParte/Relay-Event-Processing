package org.relay.app.recovery;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import org.relay.app.intake.ApiException;
import org.relay.app.intake.EventController;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class ReplayController {
    private final ReplayService replay;
    private final JsonMapper json=JsonMapper.builder(JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(4).maxNumberLength(10).build()).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public ReplayController(ReplayService replay) { this.replay=replay; }

    @PostMapping(path="/api/v1/deliveries/{id}/replays",consumes="application/json",produces="application/json")
    public ResponseEntity<ReplayService.Receipt> replay(@PathVariable String id,HttpServletRequest request) throws IOException {
        var delivery=EventController.uuid(id);
        var type=MediaType.parseMediaType(request.getContentType());
        if((type.getCharset()!=null && !StandardCharsets.UTF_8.equals(type.getCharset()))
            || (request.getHeader("Content-Encoding")!=null && !"identity".equalsIgnoreCase(request.getHeader("Content-Encoding"))))
            throw new ApiException(415,"UNSUPPORTED_MEDIA_TYPE","Use uncompressed UTF-8 application/json");
        if(request.getContentLengthLong()>1024) throw oversized();
        byte[] bytes=request.getInputStream().readNBytes(1025);
        if(bytes.length>1024) throw oversized();
        JsonNode body;
        try {
            body=json.readTree(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString());
        } catch(RuntimeException | java.nio.charset.CharacterCodingException e) {
            throw new ApiException(400,"MALFORMED_JSON","Expected one bounded JSON object with unique keys");
        }
        if(body==null || !body.isObject() || body.size()!=2 || !body.path("requestId").isString()
            || !body.path("expectedCycle").isIntegralNumber() || !body.path("expectedCycle").canConvertToInt())
            throw new ApiException(400,"INVALID_REPLAY","Supply only requestId (UUID) and expectedCycle (integer)");
        var result=replay.replay(delivery,EventController.uuid(body.path("requestId").asString()),body.path("expectedCycle").intValue());
        return ResponseEntity.status(result.duplicate()?200:202).cacheControl(CacheControl.noStore()).body(result.receipt());
    }
    private static ApiException oversized() {return new ApiException(413,"PAYLOAD_TOO_LARGE","Replay body must not exceed 1024 bytes");}
}
