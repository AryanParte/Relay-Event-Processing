package org.relay.app.intake;

import org.relay.app.routing.RoutePlanner;
import org.springframework.stereotype.Service;

@Service
public class EventIntakeService {
    private final EventParser parser;
    private final EventValidator validator;
    private final RoutePlanner routes;
    private final EventStore store;
    private final org.relay.app.observability.RelayTelemetry telemetry;

    public EventIntakeService(EventParser parser, EventValidator validator, RoutePlanner routes, EventStore store, org.relay.app.observability.RelayTelemetry telemetry) {
        this.telemetry=telemetry;
        this.parser = parser;
        this.validator = validator;
        this.routes = routes;
        this.store = store;
    }

    public EventViews.Receipt accept(byte[] body) {
        var event = parser.parse(body);
        try(var trace=telemetry.intake(event)) {
            // Known identities resolve before current validation, routes and capacity checks.
            var known=store.existing(event);
            EventViews.Receipt receipt;
            if(known.isPresent()) receipt=known.get();
            else {
                validator.validateNewEvent(event);
                var prepared=routes.plan(event.envelope().path("type").asString(),event.json());
                receipt=store.create(event,prepared);
            }
            trace.span.setAttribute("relay.event.id",receipt.eventId().toString());
            telemetry.accepted(receipt.eventId(),receipt.duplicate());
            return receipt;
        }
    }
}
