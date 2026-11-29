package org.relay.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FoundationIntegrationTest {
    @Container
    // postgres:18.7-alpine3.24, pinned by its multi-architecture digest.
    static final PostgreSQLContainer DATABASE = new PostgreSQLContainer(
            "postgres@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71");
    static final AtomicBoolean INVENTORY_HEALTHY = new AtomicBoolean(true);
    static final HttpServer INVENTORY = receiver(INVENTORY_HEALTHY);
    static final HttpServer NOTIFICATIONS = receiver(new AtomicBoolean(true));
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper mapper;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DATABASE::getJdbcUrl);
        properties.add("spring.datasource.username", DATABASE::getUsername);
        properties.add("spring.datasource.password", DATABASE::getPassword);
        properties.add("relay.inventory-url", () -> "http://127.0.0.1:" + INVENTORY.getAddress().getPort());
        properties.add("relay.notifications-url", () -> "http://127.0.0.1:" + NOTIFICATIONS.getAddress().getPort());
    }

    @AfterAll
    static void stopReceivers() { INVENTORY.stop(0); NOTIFICATIONS.stop(0); }

    @Test
    void appliesMigrationAndExposesActualReadinessAndSystemStatus() throws Exception {
        assertThat(jdbc.queryForObject("SELECT platform_name FROM relay.platform_metadata", String.class))
                .isEqualTo("Relay");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.flyway_schema_history WHERE success AND version = '1'",
                Integer.class)).isEqualTo(1);
        var health = get("/actuator/health/readiness");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(health.body()).path("status").asString()).isEqualTo("UP");
        var status = get("/api/v1/system");
        assertThat(status.headers().firstValue("cache-control")).contains("no-store");
        var body = mapper.readTree(status.body());
        assertThat(body.path("stage").asString()).isEqualTo("operations");
        assertThat(body.path("database").path("status").asString()).isEqualTo("UP");
        assertThat(body.path("database").path("migration").asString()).isEqualTo("6");
        assertThat(body.path("services").size()).isEqualTo(2);
        assertThat(body.path("services").get(0).path("status").asString()).isEqualTo("UP");
        assertThat(get("/actuator/prometheus").body()).contains("jvm_memory_used_bytes");
        assertThat(get("/api/v1/events").statusCode()).isEqualTo(200);
    }

    @Test
    void reportsAnUnhealthyReceiverIndependently() throws Exception {
        INVENTORY_HEALTHY.set(false);
        try {
            var response = get("/api/v1/system");
            assertThat(response.statusCode()).isEqualTo(200);
            var body = mapper.readTree(response.body());
            assertThat(body.path("database").path("status").asString()).isEqualTo("UP");
            assertThat(body.path("services").get(0).path("status").asString()).isEqualTo("DOWN");
            assertThat(body.path("services").get(1).path("status").asString()).isEqualTo("UP");
        } finally {
            INVENTORY_HEALTHY.set(true);
        }
    }

    @Test
    void localControlsDefaultToDisabled() throws Exception {
        var body=mapper.readTree(get("/api/v1/demo").body());
        assertThat(body.path("enabled").asBoolean()).isFalse();
        assertThat(body.path("destinations").size()).isZero();
        try(var client=HttpClient.newHttpClient()) {
            var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/demo/destinations/inventory/mode?value=UNAVAILABLE"))
                .PUT(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(404);
            assertThat(mapper.readTree(response.body()).path("code").asString()).isEqualTo("DEMO_DISABLED");
            var missing=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/demo/destinations/inventory/mode"))
                .PUT(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
            assertThat(missing.statusCode()).isEqualTo(400);
            assertThat(mapper.readTree(missing.body()).path("code").asString()).isEqualTo("INVALID_QUERY");
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private static HttpServer receiver(AtomicBoolean healthy) {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/actuator/health/readiness", exchange -> {
                byte[] body = (healthy.get() ? "{\"status\":\"UP\"}" : "{\"status\":\"DOWN\"}").getBytes();
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(healthy.get() ? 200 : 503, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
}
