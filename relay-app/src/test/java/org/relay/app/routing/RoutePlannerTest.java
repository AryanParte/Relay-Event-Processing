package org.relay.app.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.relay.adapter.PreparedRequest;
import org.relay.adapter.RequestPreparer;
import tools.jackson.databind.json.JsonMapper;

class RoutePlannerTest {
    private static final String EVENT_TYPE = "dev.relay.order.created.v1";
    private static final String EVENT = """
            {"specversion":"1.0","id":"event-1","source":"urn:relay:test",
             "type":"dev.relay.order.created.v1","datacontenttype":"application/json",
             "dataschema":"urn:relay:schema:order-created:1","time":"2026-11-28T12:00:00Z",
             "data":{"orderId":"order-1","customerId":"customer-1",
                     "items":[{"sku":"sku-1","quantity":2}]}}
            """;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final OrderRequestPreparers factory = new OrderRequestPreparers();
    private final List<RequestPreparer> preparers = List.of(
            factory.inventoryRequestPreparer(mapper), factory.notificationRequestPreparer(mapper));

    @Test
    void preparesVersionedDestinationSnapshotsDeterministically() {
        var planner = planner(defaultRoutes());
        var deliveries = planner.plan(EVENT_TYPE, EVENT);
        assertThat(deliveries).extracting(PlannedDelivery::destinationId)
                .containsExactly("inventory", "notifications");
        var inventory = deliveries.get(0);
        assertThat(inventory.adapterId()).isEqualTo("inventory-rest");
        assertThat(inventory.adapterVersion()).isEqualTo("1");
        assertThat(inventory.routeVersion()).isEqualTo("1");
        assertThat(inventory.transformVersion()).isEqualTo("1");
        assertThat(inventory.request().method()).isEqualTo("POST");
        assertThat(inventory.request().path()).isEqualTo("/api/v1/reservations");
        assertThat(mapper.readTree(inventory.request().body())).isEqualTo(mapper.readTree("""
                {"orderId":"order-1","items":[{"sku":"sku-1","quantity":2}]}
                """));
        assertThat(inventory.request().body()).isEqualTo(planner.plan(EVENT_TYPE, EVENT).get(0).request().body());
        var notification = deliveries.get(1);
        assertThat(notification.request().path()).isEqualTo("/api/v1/notifications");
        assertThat(notification.request().contentType()).isEqualTo("application/cloudevents+json");
        assertThat(mapper.readTree(notification.request().body())).isEqualTo(mapper.readTree(EVENT));
        assertThat(notification.request().headers()).isEmpty();
    }

    @Test
    void rejectsPreparedPayloadsThatViolateTargetContracts() {
        assertThatThrownBy(() -> planner(defaultRoutes()).plan(EVENT_TYPE, EVENT.replace("\"quantity\":2", "\"quantity\":0")))
                .isInstanceOfSatisfying(RoutePlanningException.class, error -> {
                    assertThat(error.code()).isEqualTo("INVALID_TARGET_PAYLOAD");
                    assertThat(error.violations()).isNotEmpty();
                });
        assertThatThrownBy(() -> planner(defaultRoutes()).plan(EVENT_TYPE, EVENT.replace("2026-11-28T12:00:00Z", "yesterday")))
                .isInstanceOfSatisfying(RoutePlanningException.class,
                        error -> assertThat(error.code()).isEqualTo("INVALID_TARGET_PAYLOAD"));
    }

    @Test
    void rejectsUnknownEventTypesAndInvalidRouteConfiguration() {
        assertThatThrownBy(() -> planner(defaultRoutes()).plan("dev.relay.unknown.v1", EVENT))
                .isInstanceOfSatisfying(RoutePlanningException.class,
                        error -> assertThat(error.code()).isEqualTo("NO_ROUTE"));
        var inventory = defaultRoutes().getFirst();
        assertThatThrownBy(() -> planner(List.of(inventory, inventory)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Duplicate destination");
        assertThatThrownBy(() -> planner(List.of(new RoutingProperties.RouteDefinition(
                EVENT_TYPE, "inventory", "missing-preparer", "1"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Unknown request preparer");
    }

    @Test
    void preparedRequestDoesNotExposeMutableBodyOrHeaders() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        Map<String, String> headers = new HashMap<>(Map.of("X-Contract", "v1"));
        var request = new PreparedRequest("POST", "/requests", "application/json", headers, body);
        body[0] = 'x';
        headers.put("X-Contract", "v2");
        request.body()[0] = 'y';
        assertThat(request.body()).isEqualTo("{}".getBytes(StandardCharsets.UTF_8));
        assertThat(request.headers()).containsEntry("X-Contract", "v1");
        assertThatThrownBy(() -> request.headers().put("X-Contract", "v3"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new PreparedRequest("POST", "//another-host/path", "application/json", Map.of(), body))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PreparedRequest("POST", "/path", "application/json", Map.of("Bad\r\nName", "value"), body))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private RoutePlanner planner(List<RoutingProperties.RouteDefinition> routes) {
        return new RoutePlanner(new RoutingProperties(routes), preparers);
    }

    private List<RoutingProperties.RouteDefinition> defaultRoutes() {
        return List.of(
                new RoutingProperties.RouteDefinition(EVENT_TYPE, "inventory", "inventory-rest", "1"),
                new RoutingProperties.RouteDefinition(EVENT_TYPE, "notifications", "json-webhook", "1"));
    }
}
