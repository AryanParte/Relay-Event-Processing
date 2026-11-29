package org.relay.app.routing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.relay.adapter.RequestPreparer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@EnableConfigurationProperties(RoutingProperties.class)
public class RoutePlanner {
    private final Map<String, List<ConfiguredRoute>> routes;

    public RoutePlanner(RoutingProperties properties, List<RequestPreparer> preparers) {
        Map<String, RequestPreparer> registry = new HashMap<>();
        for (RequestPreparer preparer : preparers) {
            requireToken(preparer.id(), "preparer ID");
            requireToken(preparer.version(), "preparer version");
            if (registry.putIfAbsent(preparer.id(), preparer) != null) {
                throw new IllegalArgumentException("Duplicate request preparer: " + preparer.id());
            }
        }
        Map<String, List<ConfiguredRoute>> configured = new LinkedHashMap<>();
        for (var definition : properties.routes()) {
            if (definition.eventType() == null || definition.eventType().isBlank()
                    || definition.eventType().length() > 256) {
                throw new IllegalArgumentException("Route event type must be a nonblank value up to 256 characters");
            }
            requireToken(definition.destinationId(), "destination ID");
            requireToken(definition.routeVersion(), "route version");
            RequestPreparer preparer = registry.get(definition.preparerId());
            if (preparer == null) {
                throw new IllegalArgumentException("Unknown request preparer: " + definition.preparerId());
            }
            configured.computeIfAbsent(definition.eventType(), ignored -> new ArrayList<>())
                    .add(new ConfiguredRoute(definition, preparer));
        }
        configured.replaceAll((eventType, definitions) -> {
            var destinations = new HashSet<String>();
            for (var route : definitions) {
                if (!destinations.add(route.definition().destinationId())) {
                    throw new IllegalArgumentException("Duplicate destination for event type " + eventType);
                }
            }
            return List.copyOf(definitions);
        });
        this.routes = Map.copyOf(configured);
    }

    public List<PlannedDelivery> plan(String eventType, String normalizedEventJson) {
        var selected = routes.getOrDefault(eventType, List.of());
        if (selected.isEmpty()) {
            throw new RoutePlanningException("NO_ROUTE", "No configured route accepts this event type",
                    List.of(new RoutePlanningException.Violation("/type", "No matching route")));
        }
        return selected.stream().map(route -> {
            var definition = route.definition();
            var preparer = route.preparer();
            return new PlannedDelivery(definition.destinationId(), preparer.id(), preparer.version(),
                    definition.routeVersion(), preparer.version(), preparer.prepare(normalizedEventJson));
        }).toList();
    }

    private static void requireToken(String value, String field) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("Invalid " + field);
        }
    }

    private record ConfiguredRoute(RoutingProperties.RouteDefinition definition, RequestPreparer preparer) {}
}
