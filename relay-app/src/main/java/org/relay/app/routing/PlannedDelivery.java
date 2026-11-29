package org.relay.app.routing;

import org.relay.adapter.PreparedRequest;

/** Frozen route and transformation identity alongside its prepared request. */
public record PlannedDelivery(String destinationId, String adapterId, String adapterVersion,
                              String routeVersion, String transformVersion, PreparedRequest request) {}
