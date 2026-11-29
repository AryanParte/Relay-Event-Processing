package org.relay.app.intake;

import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import org.springframework.stereotype.Component;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class EventParser {
    private final JsonMapper json = JsonMapper.builder(JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(StreamReadConstraints.builder()
                            .maxNestingDepth(64).maxNumberLength(128).maxStringLength(262144).build())
                    .build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
            .build();

    public ParsedEvent parse(byte[] body) {
        JsonNode node;
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(body)).toString();
            node = json.readTree(text);
        } catch (RuntimeException | CharacterCodingException e) {
            throw new ApiException(400, "MALFORMED_JSON",
                    "Expected one JSON object with unique keys, bounded depth, and valid numbers");
        }
        if (node == null || node.isMissingNode()) {
            throw new ApiException(400, "MALFORMED_JSON", "Expected a JSON event body");
        }
        if (!(node instanceof ObjectNode envelope)) {
            throw ApiException.invalid("INVALID_ENVELOPE", "The event envelope must be an object", "/");
        }
        validateStorageValues(envelope, "");
        String source = identity(envelope, "source", 1024);
        String producerId = identity(envelope, "id", 256);
        var semantic = envelope.deepCopy();
        semantic.remove("traceparent");
        semantic.remove("tracestate");
        return new ParsedEvent(source, producerId, envelope,
                json.writeValueAsString(envelope), json.writeValueAsString(semantic));
    }

    private static String identity(ObjectNode envelope, String key, int maxBytes) {
        var value = envelope.get(key);
        if (value == null || !value.isString() || value.stringValue().isEmpty()
                || value.stringValue().getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw ApiException.invalid("INVALID_ENVELOPE", key + " must be nonempty and at most "
                    + maxBytes + " UTF-8 bytes", "/" + key);
        }
        return value.stringValue();
    }

    // PostgreSQL jsonb rejects NUL and unpaired surrogate escapes. Check before any SQL cast.
    private static void validateStorageValues(JsonNode node, String path) {
        if (node.isString()) {
            validateString(node.stringValue(), path);
        } else if (node.isNumber()) {
            var value = node.decimalValue();
            long integralDigits = (long) value.precision() - value.scale();
            if (integralDigits > 1000 || value.scale() > 1000) {
                throw ApiException.invalid("INVALID_ENVELOPE", "Numeric precision exceeds Relay's limit", path);
            }
        } else if (node.isObject()) {
            for (var entry : node.properties()) {
                String childPath = path + "/" + entry.getKey().replace("~", "~0").replace("/", "~1");
                validateString(entry.getKey(), path);
                validateStorageValues(entry.getValue(), childPath);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) validateStorageValues(node.get(i), path + "/" + i);
        }
    }

    private static void validateString(String value, String path) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == 0 || Character.isLowSurrogate(c)) {
                throw ApiException.invalid("INVALID_ENVELOPE", "String contains an unsupported Unicode value", path);
            }
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) {
                    throw ApiException.invalid("INVALID_ENVELOPE", "String contains an unpaired surrogate", path);
                }
            }
        }
    }
}
