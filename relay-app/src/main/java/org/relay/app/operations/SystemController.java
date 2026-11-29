package org.relay.app.operations;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;

import org.relay.app.transport.DeadlineHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class SystemController {
    private static final Logger LOG = LoggerFactory.getLogger(SystemController.class);
    private final JdbcTemplate jdbc;
    private final DeadlineHttpClient http;
    private final JsonMapper json;
    private final String version;
    private final URI inventory;
    private final URI notifications;

    public SystemController(JdbcTemplate jdbc, DeadlineHttpClient http, JsonMapper json,
                            ObjectProvider<BuildProperties> build,
                            @Value("${relay.inventory-url}") URI inventory,
                            @Value("${relay.notifications-url}") URI notifications) {
        this.jdbc = jdbc;
        this.http = http;
        this.json = json;
        this.version = build.getIfAvailable() == null ? "development" : build.getObject().getVersion();
        this.inventory = inventory;
        this.notifications = notifications;
    }

    @GetMapping("/api/v1/system")
    public ResponseEntity<SystemStatus> system() {
        var status = new SystemStatus("Relay", version, "operations", database(), List.of(
                service("inventory", "Inventory", inventory),
                service("notifications", "Notifications", notifications)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(status);
    }

    private DatabaseStatus database() {
        try {
            String migration = jdbc.queryForObject(
                    "SELECT version FROM relay.flyway_schema_history WHERE success AND version IS NOT NULL "
                            + "ORDER BY installed_rank DESC LIMIT 1", String.class);
            return new DatabaseStatus("UP", migration);
        } catch (DataAccessException e) {
            LOG.warn("Database health probe failed: {}", e.getClass().getSimpleName());
            return new DatabaseStatus("DOWN", null);
        }
    }

    private ServiceStatus service(String id, String name, URI baseUrl) {
        try {
            var request = HttpRequest.newBuilder(baseUrl.resolve("/actuator/health/readiness")).GET().build();
            var response = http.send(request, Duration.ofMillis(800));
            boolean healthy = response.statusCode() == 200
                    && "UP".equals(json.readTree(response.body()).path("status").asString());
            return new ServiceStatus(id, name, healthy ? "UP" : "DOWN");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ServiceStatus(id, name, "DOWN");
        } catch (Exception e) {
            return new ServiceStatus(id, name, "DOWN");
        }
    }

    public record SystemStatus(String application, String version, String stage,
                               DatabaseStatus database, List<ServiceStatus> services) {}
    public record DatabaseStatus(String status, String migration) {}
    public record ServiceStatus(String id, String name, String status) {}

    @Configuration(proxyBeanMethods = false)
    static class TransportConfiguration {
        @Bean(destroyMethod = "close")
        DeadlineHttpClient deadlineHttpClient() {
            return new DeadlineHttpClient(Duration.ofMillis(500), 64 * 1024);
        }
    }
}
