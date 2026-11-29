package org.relay.app.routing;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("relay.routing")
public record RoutingProperties(List<RouteDefinition> routes) {
    public RoutingProperties {
        routes = routes == null ? List.of() : List.copyOf(routes);
    }

    public record RouteDefinition(String eventType, String destinationId,
                                  String preparerId, String routeVersion) {}
}
