package org.relay.app.intake;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

public final class EventViews {
    private EventViews() {}

    public record DeliverySummary(UUID deliveryId, String destinationId, String status) {}
    public record Receipt(UUID eventId, String source, String id, String type, OffsetDateTime acceptedAt,
                          String status, boolean duplicate, List<DeliverySummary> deliveries) {}
    public record EventSummary(UUID eventId, String source, String id, String type, OffsetDateTime acceptedAt,
                               String status, int deliveryCount) {}
    public record EventPage(List<EventSummary> items, int limit, int offset, boolean hasMore) {}
    public record RequestView(String method, String path, String contentType, JsonNode headers, JsonNode body) {}
    public record DeliveryDetail(UUID deliveryId, UUID eventId, String destinationId, String status,
                                 String idempotencyKey, String adapterId, String adapterVersion,
                                 String routeVersion, String transformVersion, RequestView preparedRequest, String lastOutcome, Integer lastHttpStatus) {}
}
