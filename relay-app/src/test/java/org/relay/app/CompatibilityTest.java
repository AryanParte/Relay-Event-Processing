package org.relay.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Error;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.cloudevents.core.builder.CloudEventBuilder;
import io.cloudevents.jackson3.JsonFormat;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Exercises the pinned libraries together; this does not test Relay delivery behavior. */
class CompatibilityTest {

    @Test
    void structuredEventsShareJackson3WithSchemaValidationAndBreakerMetrics() {
        var mapper = JsonMapper.builder().build();
        var format = new JsonFormat();
        var schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                .getSchema(mapper.readTree("""
                        {
                          "$schema": "https://json-schema.org/draft/2020-12/schema",
                          "type": "object",
                          "properties": {
                            "quantity": { "type": "integer", "minimum": 1 }
                          },
                          "required": ["quantity"],
                          "additionalProperties": false
                        }
                        """));
        var data = mapper.readTree("{\"quantity\":2}");
        var event = CloudEventBuilder.v1()
                .withId("compatibility-1")
                .withSource(URI.create("urn:relay:compatibility"))
                .withType("dev.relay.compatibility")
                .withData("application/json", mapper.writeValueAsBytes(data))
                .build();
        var breakers = CircuitBreakerRegistry.ofDefaults();
        var breaker = breakers.circuitBreaker("compatibility");

        var meters = new SimpleMeterRegistry();
        try {
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(meters);

            byte[] encoded = breaker.executeSupplier(() -> format.serialize(event));
            var envelope = mapper.readTree(encoded);
            var decoded = format.deserialize(encoded);

            assertThat(envelope.get("specversion").stringValue()).isEqualTo("1.0");
            assertThat(envelope.get("data")).isEqualTo(data);
            assertThat(decoded.getId()).isEqualTo(event.getId());
            assertThat(decoded.getSource()).isEqualTo(event.getSource());
            assertThat(decoded.getData()).isNotNull();
            assertThat(mapper.readTree(decoded.getData().toBytes())).isEqualTo(data);
            assertThat(schema.validate(envelope.get("data"))).isEmpty();

            var invalidEvent = CloudEventBuilder.from(event)
                    .withData(mapper.writeValueAsBytes(mapper.readTree("{\"quantity\":0}")))
                    .build();
            var invalidEnvelope = mapper.readTree(format.serialize(invalidEvent));
            assertThat(schema.validate(invalidEnvelope.get("data")))
                    .extracting(Error::getKeyword)
                    .containsExactly("minimum");

            assertThat(meters.get("resilience4j.circuitbreaker.calls")
                    .tags("name", "compatibility", "kind", "successful")
                    .timer()
                    .count()).isEqualTo(1L);
        } finally {
            meters.close();
        }
    }
}
