package org.relay.app.intake;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.path.PathType;
import io.cloudevents.jackson3.JsonFormat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class EventValidator {
    public static final String ORDER_TYPE = "dev.relay.order.created.v1";
    public static final String ORDER_SCHEMA = "urn:relay:schema:order-created:1";
    private final Schema envelopeSchema;
    private final Schema orderSchema;

    public EventValidator() throws IOException {
        var registry = SchemaRegistry.builder()
                .defaultDialectId(SpecificationVersion.DRAFT_2020_12.getDialectId())
                .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true)
                        .pathType(PathType.JSON_POINTER).build())
                .build();
        envelopeSchema = load(registry, "schemas/cloudevent-envelope-v1.json");
        orderSchema = load(registry, "schemas/order-created-v1.json");
    }

    public void validateNewEvent(ParsedEvent event) {
        validate(envelopeSchema, event.envelope(), "INVALID_ENVELOPE", "Envelope validation failed", "");
        String type = event.envelope().path("type").asString();
        if (!ORDER_TYPE.equals(type)) {
            throw ApiException.invalid("UNKNOWN_EVENT_TYPE", "Unsupported event type", "/type");
        }
        if (!ORDER_SCHEMA.equals(event.envelope().path("dataschema").asString())) {
            throw ApiException.invalid("UNKNOWN_SCHEMA", "Unsupported event schema", "/dataschema");
        }
        // SDK validation supplements the explicit structured-JSON subset schema.
        try {
            new JsonFormat().deserialize(event.json().getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw ApiException.invalid("INVALID_ENVELOPE", "Invalid CloudEvents structured envelope", "/");
        }
        validate(orderSchema, event.envelope().get("data"), "INVALID_EVENT_DATA", "Order data validation failed", "/data");
    }

    private static Schema load(SchemaRegistry registry, String path) throws IOException {
        // Only these local files are resolved; event dataschema never becomes a resource URL.
        try (var stream = new ClassPathResource(path).getInputStream()) {
            return registry.getSchema(JsonMapper.builder().build().readTree(stream));
        }
    }

    private static void validate(Schema schema, JsonNode node, String code, String message, String prefix) {
        List<ApiException.Violation> errors = schema.validate(node).stream().limit(20)
                .map(error -> new ApiException.Violation(prefix + error.getInstanceLocation(), error.getMessage()))
                .toList();
        if (!errors.isEmpty()) throw new ApiException(422, code, message, errors);
    }
}
