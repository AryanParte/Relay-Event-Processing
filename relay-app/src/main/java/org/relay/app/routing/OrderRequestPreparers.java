package org.relay.app.routing;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.path.PathType;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.util.Map;
import java.util.function.Function;
import org.relay.adapter.PreparedRequest;
import org.relay.adapter.RequestPreparer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class OrderRequestPreparers {
    @Bean
    RequestPreparer inventoryRequestPreparer(JsonMapper mapper) {
        return new JsonRequestPreparer("inventory-rest", "/api/v1/reservations", "application/json",
                "schemas/inventory-reservation-v1.json", mapper, event -> {
                    var result = mapper.createObjectNode();
                    result.set("orderId", event.path("data").path("orderId"));
                    result.set("items", event.path("data").path("items"));
                    return result;
                });
    }

    @Bean
    RequestPreparer notificationRequestPreparer(JsonMapper mapper) {
        return new JsonRequestPreparer("json-webhook", "/api/v1/notifications", "application/cloudevents+json",
                "schemas/notification-v1.json", mapper, Function.identity());
    }

    private static final class JsonRequestPreparer implements RequestPreparer {
        private final String id;
        private final String path;
        private final String contentType;
        private final JsonMapper mapper;
        private final Schema schema;
        private final Function<JsonNode, JsonNode> transform;

        private JsonRequestPreparer(String id, String path, String contentType, String schemaResource,
                                   JsonMapper mapper, Function<JsonNode, JsonNode> transform) {
            this.id = id;
            this.path = path;
            this.contentType = contentType;
            this.mapper = mapper;
            this.transform = transform;
            try (var input = new ClassPathResource(schemaResource).getInputStream()) {
                this.schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                                builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder()
                                        .formatAssertionsEnabled(true).pathType(PathType.JSON_POINTER).build()))
                        .getSchema(mapper.readTree(input));
            } catch (IOException e) {
                throw new IllegalStateException("Cannot load local target schema: " + schemaResource, e);
            }
        }

        @Override public String id() { return id; }
        @Override public String version() { return "1"; }

        @Override
        public PreparedRequest prepare(String normalizedEventJson) {
            JsonNode payload = transform.apply(mapper.readTree(normalizedEventJson));
            var errors = schema.validate(payload);
            if (!errors.isEmpty()) {
                var violations = errors.stream().limit(20)
                        .map(error -> new RoutePlanningException.Violation(
                                error.getInstanceLocation().toString(), error.getMessage())).toList();
                throw new RoutePlanningException("INVALID_TARGET_PAYLOAD",
                        "Prepared request does not match destination schema", violations);
            }
            return new PreparedRequest("POST", path, contentType, Map.of(), mapper.writeValueAsBytes(payload));
        }
    }
}
