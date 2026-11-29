package org.relay.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.relay.app.routing.RoutePlanner;
import org.relay.app.routing.RoutePlanningException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Exercises the HTTP/transaction boundary against a real, isolated PostgreSQL server. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IntakeIntegrationTest {
    @Container
    static final PostgreSQLContainer DATABASE = new PostgreSQLContainer(
            "postgres@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71")
            .withInitScript("intake-init.sql");
    static final AtomicInteger RECEIVER_REQUESTS = new AtomicInteger();
    static final HttpServer RECEIVER = receiver();
    static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(2)).build();
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper mapper;
    @MockitoSpyBean RoutePlanner routes;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DATABASE::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "relay_intake_app");
        properties.add("spring.datasource.password", () -> "intake_test_password");
        properties.add("relay.inventory-url", () -> "http://127.0.0.1:" + RECEIVER.getAddress().getPort());
        properties.add("relay.notifications-url", () -> "http://127.0.0.1:" + RECEIVER.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        HTTP.close();
        RECEIVER.stop(0);
    }

    @Test
    void commitsEventAndTwoImmutablePreparedDeliveriesBeforeReturningReceipt() throws Exception {
        int eventsBefore = count("events");
        int deliveriesBefore = count("deliveries");
        int receiverRequestsBefore = RECEIVER_REQUESTS.get();
        String producerId = id();
        var response = post(event(producerId, 2));
        assertStatus(response, 202);
        var receipt = json(response);
        UUID.fromString(receipt.path("eventId").asString());
        assertThat(receipt.path("id").asString()).isEqualTo(producerId);
        assertThat(receipt.path("source").asString()).isEqualTo("urn:relay:test");
        assertThat(receipt.path("type").asString()).isEqualTo("dev.relay.order.created.v1");
        assertThat(receipt.path("acceptedAt").asString()).isNotBlank();
        assertThat(receipt.path("status").asString()).isEqualTo("PENDING");
        assertThat(receipt.path("duplicate").asBoolean()).isFalse();
        assertThat(receipt.path("deliveries").size()).isEqualTo(2);
        String location = "/api/v1/events/" + receipt.path("eventId").asString();
        assertThat(response.headers().firstValue("location")).contains(location);
        assertThat(json(get(location)).path("eventId").asString()).isEqualTo(receipt.path("eventId").asString());
        for (var delivery : receipt.path("deliveries")) {
            assertThat(delivery.path("status").asString()).isEqualTo("PENDING");
            var detailsResponse = get("/api/v1/deliveries/" + delivery.path("deliveryId").asString());
            assertStatus(detailsResponse, 200);
            var details = json(detailsResponse);
            assertThat(details.path("idempotencyKey").asString()).isNotBlank();
            assertThat(details.path("preparedRequest").path("method").asString()).isEqualTo("POST");
            assertThat(details.path("preparedRequest").path("path").asString()).startsWith("/api/v1/");
            assertThat(details.path("preparedRequest").path("body").isObject()).isTrue();
        }
        assertThat(count("events")).isEqualTo(eventsBefore + 1);
        assertThat(count("deliveries")).isEqualTo(deliveriesBefore + 2);
        assertThat(RECEIVER_REQUESTS).hasValue(receiverRequestsBefore);
    }

    @Test
    void equivalentDuplicatesReturnOriginalReceiptAndConflictOnChangedContent() throws Exception {
        String payload = event(id(), 2);
        var accepted = post(payload);
        assertStatus(accepted, 202);
        var original = json(accepted);
        int events = count("events");
        int deliveries = count("deliveries");
        var duplicate = post(payload);
        assertStatus(duplicate, 200);
        assertThat(json(duplicate).path("duplicate").asBoolean()).isTrue();
        assertThat(json(duplicate).path("eventId")).isEqualTo(original.path("eventId"));
        assertThat(json(duplicate).path("acceptedAt")).isEqualTo(original.path("acceptedAt"));
        assertThat(json(duplicate).path("deliveries")).isEqualTo(original.path("deliveries"));
        assertStatus(post(payload.replace("\"quantity\":2", "\"quantity\":3")), 409);
        assertThat(count("events")).isEqualTo(events);
        assertThat(count("deliveries")).isEqualTo(deliveries);
    }

    @Test
    void numericAndObjectOrderEquivalenceUsesJsonSemantics() throws Exception {
        String payload = event(id(), 2);
        var accepted = post(payload);
        assertStatus(accepted, 202);
        String equivalent = payload.replace("\"quantity\":2", "\"quantity\":2.0")
                .replace("\"orderId\":\"order-1\",\"customerId\":\"customer-1\"",
                        "\"customerId\":\"customer-1\",\"orderId\":\"order-1\"");
        var duplicate = post(equivalent);
        assertStatus(duplicate, 200);
        assertThat(json(duplicate).path("eventId")).isEqualTo(json(accepted).path("eventId"));
    }

    @Test
    void transportTraceContextDoesNotCreateAnotherEvent() throws Exception {
        String payload = event(id(), 2).replace("\"data\":", "\"traceparent\":\"00-11111111111111111111111111111111-2222222222222222-01\",\"data\":");
        var accepted = post(payload, "application/cloudevents+json", false,
                "traceparent", "00-11111111111111111111111111111111-2222222222222222-01");
        assertStatus(accepted, 202);
        var duplicate = post(payload.replace("11111111111111111111111111111111-2222222222222222",
                        "33333333333333333333333333333333-4444444444444444"), "application/cloudevents+json", false,
                "traceparent", "00-33333333333333333333333333333333-4444444444444444-01");
        assertStatus(duplicate, 200);
        assertThat(json(duplicate).path("eventId")).isEqualTo(json(accepted).path("eventId"));
    }

    @Test
    void existingIdentityReturnsItsOriginalSnapshotAfterCurrentRoutesRejectNewEvents() throws Exception {
        String payload = event(id(), 2);
        var accepted = post(payload);
        assertStatus(accepted, 202);
        var original = json(accepted);
        var detailsBefore = new ArrayList<JsonNode>();
        for (var delivery : original.path("deliveries")) {
            detailsBefore.add(json(get("/api/v1/deliveries/" + delivery.path("deliveryId").asString())));
        }
        doThrow(new RoutePlanningException("NO_ROUTE", "Routes removed by test", List.of()))
                .when(routes).plan(anyString(), anyString());
        try {
            var duplicate = post(payload);
            assertStatus(duplicate, 200);
            assertThat(json(duplicate).path("eventId")).isEqualTo(original.path("eventId"));
            assertThat(json(duplicate).path("deliveries")).isEqualTo(original.path("deliveries"));
            for (int i = 0; i < original.path("deliveries").size(); i++) {
                String deliveryId = original.path("deliveries").get(i).path("deliveryId").asString();
                assertThat(json(get("/api/v1/deliveries/" + deliveryId))).isEqualTo(detailsBefore.get(i));
            }
            var fresh = post(event(id(), 2));
            assertStatus(fresh, 422);
            assertThat(json(fresh).path("code").asString()).isEqualTo("NO_ROUTE");
        } finally {
            reset(routes);
        }
    }

    @Test
    void concurrentIdenticalRequestsCreateExactlyOneFanOut() throws Exception {
        String payload = event(id(), 2);
        int events = count("events");
        int deliveries = count("deliveries");
        var responses = concurrent(IntStream.range(0, 12).mapToObj(ignored -> payload).toList());
        assertThat(responses.stream().filter(r -> r.statusCode() == 202).count()).isEqualTo(1);
        assertThat(responses.stream().filter(r -> r.statusCode() == 200).count()).isEqualTo(11);
        assertThat(responses.stream().map(r -> json(r).path("eventId").asString()).distinct().count()).isEqualTo(1);
        assertThat(count("events")).isEqualTo(events + 1);
        assertThat(count("deliveries")).isEqualTo(deliveries + 2);
    }

    @Test
    void concurrentConflictingRequestsChooseOneContentWithoutPartialFanOut() throws Exception {
        String producerId = id();
        int events = count("events");
        int deliveries = count("deliveries");
        var responses = concurrent(IntStream.range(0, 10).mapToObj(i -> event(producerId, i % 2 + 1)).toList());
        assertThat(responses.stream().filter(r -> r.statusCode() == 202).count()).isEqualTo(1);
        assertThat(responses.stream().filter(r -> r.statusCode() == 200).count()).isEqualTo(4);
        assertThat(responses.stream().filter(r -> r.statusCode() == 409).count()).isEqualTo(5);
        assertThat(count("events")).isEqualTo(events + 1);
        assertThat(count("deliveries")).isEqualTo(deliveries + 2);
    }

    @Test
    void rejectsMalformedAmbiguousAndTrailingJsonWithoutWrites() throws Exception {
        int events = count("events");
        int deliveries = count("deliveries");
        assertStatus(post("{\"id\":"), 400);
        assertStatus(post(event(id(), 2) + " {}"), 400);
        assertStatus(post(event(id(), 2).replace("\"quantity\":2", "\"quantity\":2,\"quantity\":3")), 400);
        assertThat(count("events")).isEqualTo(events);
        assertThat(count("deliveries")).isEqualTo(deliveries);
    }

    @Test
    void rejectsInvalidUtf8WithoutReplacingBytesOrPersistingAnEvent() throws Exception {
        int events = count("events");
        int deliveries = count("deliveries");
        String payload = event(id(), 2);
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        int offset = payload.indexOf("order-1");
        bytes[offset] = (byte) 0xc3;
        bytes[offset + 1] = (byte) 0x28; // Invalid continuation after a two-byte UTF-8 lead byte.
        var response = HTTP.send(HttpRequest.newBuilder(uri("/api/v1/events"))
                        .timeout(Duration.ofSeconds(15)).header("Content-Type", "application/cloudevents+json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertStatus(response, 400);
        assertThat(count("events")).isEqualTo(events);
        assertThat(count("deliveries")).isEqualTo(deliveries);
    }

    @Test
    void rejectsInvalidUnsupportedAndUnknownContractsWithoutWrites() throws Exception {
        int events = count("events");
        int deliveries = count("deliveries");
        var invalid = post(event(id(), 0));
        assertStatus(invalid, 422);
        assertThat(invalid.body()).contains("quantity");
        assertStatus(post(event(id(), 2).replace("dev.relay.order.created.v1", "dev.relay.unknown.v1")), 422);
        assertStatus(post(event(id(), 2).replace("urn:relay:schema:order-created:1", "urn:relay:schema:order-created:99")), 422);
        assertStatus(post(event(id(), 2).replace("\"specversion\":\"1.0\",", "")), 422);
        assertStatus(post(event(id(), 2), "text/plain", false), 415);
        assertThat(count("events")).isEqualTo(events);
        assertThat(count("deliveries")).isEqualTo(deliveries);
    }

    @Test
    void rejectsValuesThatCannotSafelyEnterPostgresJsonb() throws Exception {
        int events = count("events");
        int deliveries = count("deliveries");
        String nul = "\\" + "u0000";
        String loneSurrogate = "\\" + "uD800";
        assertStatus(post(event(id(), 2).replace("order-1", "order" + nul)), 422);
        assertStatus(post(event(id(), 2).replace("order-1", "order" + loneSurrogate)), 422);
        assertStatus(post(event(id(), 2).replace("\"quantity\":2", "\"quantity\":1e1001")), 422);
        assertStatus(post(event(id(), 2).replace("\"quantity\":2", "\"quantity\":" + "[".repeat(65) + "1" + "]".repeat(65))), 400);
        assertThat(count("events")).isEqualTo(events);
        assertThat(count("deliveries")).isEqualTo(deliveries);
    }

    @Test
    void boundsFixedLengthAndChunkedBodiesBeforeAcceptance() throws Exception {
        int events = count("events");
        String oversized = " ".repeat(256 * 1024 + 1);
        assertStatus(post(oversized), 413);
        assertStatus(post(oversized, "application/cloudevents+json", true), 413);
        assertThat(count("events")).isEqualTo(events);
    }

    @Test
    void readsOfMissingIdentitiesReturnNotFound() throws Exception {
        assertStatus(get("/api/v1/events/" + id()), 404);
        assertStatus(get("/api/v1/deliveries/" + id()), 404);
    }

    @Test
    void databaseFailureOnSecondDeliveryRollsBackEventAndFirstDelivery() throws Exception {
        int events = count("events");
        int deliveries = count("deliveries");
        String payload = event(id(), 2);
        try {
            admin("""
                CREATE FUNCTION relay.reject_second_delivery() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  IF EXISTS (SELECT 1 FROM relay.deliveries WHERE event_id = NEW.event_id) THEN
                    RAISE EXCEPTION 'Injected second delivery failure' USING ERRCODE = 'XX000';
                  END IF;
                  RETURN NEW;
                END;
                $$;
                CREATE TRIGGER intake_atomicity_fault BEFORE INSERT ON relay.deliveries
                  FOR EACH ROW EXECUTE FUNCTION relay.reject_second_delivery();
                """);
            var failed = post(payload);
            assertStatus(failed, 503);
            assertThat(failed.headers().firstValue("location")).isEmpty();
            assertThat(count("events")).isEqualTo(events);
            assertThat(count("deliveries")).isEqualTo(deliveries);
        } finally {
            admin("DROP TRIGGER IF EXISTS intake_atomicity_fault ON relay.deliveries; "
                    + "DROP FUNCTION IF EXISTS relay.reject_second_delivery();");
        }
        assertStatus(post(payload), 202);
        assertThat(count("events")).isEqualTo(events + 1);
        assertThat(count("deliveries")).isEqualTo(deliveries + 2);
    }

    @Test
    void realDatabaseConnectionOutageNeverReturnsAnAcceptanceReceipt() throws Exception {
        String payload = event(id(), 2);
        int events = count("events");
        int deliveries = count("deliveries");
        try {
            admin("ALTER ROLE relay_intake_app NOLOGIN; "
                    + "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE usename = 'relay_intake_app';");
            var failed = post(payload);
            assertStatus(failed, 503);
            assertThat(failed.headers().firstValue("location")).isEmpty();
        } finally {
            admin("ALTER ROLE relay_intake_app LOGIN;");
        }
        // Recently borrowed Hikari connections can briefly bypass validation. Allow the pool
        // to discover terminated sockets and reconnect, without requiring instant recovery.
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        HttpResponse<String> recovered;
        do {
            Thread.sleep(600);
            recovered = post(payload);
            if (recovered.statusCode() == 202) break;
            assertStatus(recovered, 503);
            assertThat(recovered.headers().firstValue("location")).isEmpty();
        } while (System.nanoTime() < deadline);
        assertStatus(recovered, 202);
        assertThat(count("events")).isEqualTo(events + 1);
        assertThat(count("deliveries")).isEqualTo(deliveries + 2);
    }

    @Test
    void webhookUsesCanonicalIdentityValidationAndDeduplication() throws Exception {
        String key=id();
        String data="{\"orderId\":\"order-1\",\"customerId\":\"customer-1\",\"items\":[{\"sku\":\"SKU-1\",\"quantity\":2}]}";
        var request=HttpRequest.newBuilder(uri("/webhooks/orders"))
                .header("Content-Type","application/json").header("X-Order-Event-Id",key)
                .POST(HttpRequest.BodyPublishers.ofString(data)).build();
        var first=HTTP.send(request,HttpResponse.BodyHandlers.ofString());
        assertStatus(first,202);
        assertThat(json(first).path("source").asString()).isEqualTo("urn:relay:webhooks:orders");
        var second=HTTP.send(request,HttpResponse.BodyHandlers.ofString());
        assertStatus(second,200);
        assertThat(json(second).path("eventId")).isEqualTo(json(first).path("eventId"));
        var conflict=HttpRequest.newBuilder(uri("/webhooks/orders"))
                .header("Content-Type","application/json").header("X-Order-Event-Id",key)
                .POST(HttpRequest.BodyPublishers.ofString(data.replace("quantity\":2","quantity\":3"))).build();
        assertStatus(HTTP.send(conflict,HttpResponse.BodyHandlers.ofString()),409);
    }

    private List<HttpResponse<String>> concurrent(List<String> payloads) throws Exception {
        var ready = new CountDownLatch(payloads.size());
        var go = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<String>>> futures = new ArrayList<>();
            for (String payload : payloads) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!go.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start latch timed out");
                    return post(payload);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<HttpResponse<String>> result = new ArrayList<>();
            for (var future : futures) result.add(future.get(20, TimeUnit.SECONDS));
            return result;
        } finally {
            go.countDown();
        }
    }

    @Test
    void searchesProducerSourceAndReceiptWithLiteralQueriesAndStatusPagination() throws Exception {
        String prefix="search-"+id();
        var first=json(post(event(prefix+"-one",1)));
        var second=json(post(event(prefix+"-two",1)));
        String base="/api/v1/events?q="+prefix+"&limit=1";
        var page=json(get(base));
        assertThat(page.path("items").size()).isEqualTo(1);
        assertThat(page.path("hasMore").asBoolean()).isTrue();
        assertThat(page.path("items").get(0).path("eventId").asString()).isEqualTo(second.path("eventId").asString());
        var next=json(get(base+"&offset=1"));
        assertThat(next.path("hasMore").asBoolean()).isFalse();
        assertThat(next.path("items").get(0).path("eventId").asString()).isEqualTo(first.path("eventId").asString());
        assertThat(json(get("/api/v1/events?q="+first.path("eventId").asString())).path("items").size()).isEqualTo(1);
        assertThat(json(get("/api/v1/events?q="+prefix.toUpperCase()+"&status=PENDING")).path("items").size()).isEqualTo(2);
        assertThat(json(get("/api/v1/events?q="+prefix+"&status=DELIVERED")).path("items").size()).isZero();
        assertThat(json(get("/api/v1/events?q=%25")).path("items").size()).isZero();
        assertThat(json(get("/api/v1/events?q=urn%3Arelay%3Atest")).path("items").size()).isGreaterThanOrEqualTo(2);
        assertStatus(get("/api/v1/events?q="+"x".repeat(129)),400);
        assertStatus(get("/api/v1/events?status=DEAD_LETTER"),400);
        assertStatus(get("/api/v1/events?q=%00"),400);
    }

    private HttpResponse<String> post(String body) throws Exception {
        return post(body, "application/cloudevents+json", false);
    }

    private HttpResponse<String> post(String body, String contentType, boolean chunked, String... headers)
            throws Exception {
        var builder = HttpRequest.newBuilder(uri("/api/v1/events"))
                .timeout(Duration.ofSeconds(15)).header("Content-Type", contentType);
        if (headers.length > 0) builder.headers(headers);
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        var publisher = chunked ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(bytes))
                : HttpRequest.BodyPublishers.ofByteArray(bytes);
        return HTTP.send(builder.POST(publisher).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
    private JsonNode json(HttpResponse<String> response) { return mapper.readTree(response.body()); }
    private int count(String table) { return jdbc.queryForObject("SELECT count(*) FROM relay." + table, Integer.class); }
    private static String id() { return UUID.randomUUID().toString(); }
    private static void assertStatus(HttpResponse<String> response, int expected) {
        assertThat(response.statusCode()).as("HTTP body: %s", response.body()).isEqualTo(expected);
    }

    private static void admin(String sql) throws Exception {
        try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
             var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String event(String producerId, int quantity) {
        return """
                {"specversion":"1.0","id":"%s","source":"urn:relay:test",\
                "type":"dev.relay.order.created.v1","datacontenttype":"application/json",\
                "dataschema":"urn:relay:schema:order-created:1",\
                "data":{"orderId":"order-1","customerId":"customer-1",\
                "items":[{"sku":"SKU-1","quantity":%d}]}}
                """.formatted(producerId, quantity);
    }

    private static HttpServer receiver() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                RECEIVER_REQUESTS.incrementAndGet();
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
}
