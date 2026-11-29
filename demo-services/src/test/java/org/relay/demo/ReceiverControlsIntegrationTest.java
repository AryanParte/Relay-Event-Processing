package org.relay.demo;

import static org.assertj.core.api.Assertions.*;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="relay.demo.controls-enabled=true")
class ReceiverControlsIntegrationTest {
    @Container static final PostgreSQLContainer DATABASE=new PostgreSQLContainer("postgres@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71");
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url",DATABASE::getJdbcUrl);p.add("spring.datasource.username",DATABASE::getUsername);p.add("spring.datasource.password",DATABASE::getPassword);
    }
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReceiverStore store;
    @org.junit.jupiter.api.BeforeEach void reset() {
        jdbc.execute("TRUNCATE receiver_effects, receiver_inbox");
        controls.set(DemoControls.Mode.HEALTHY);
    }
    @org.junit.jupiter.api.AfterEach void restore() {controls.set(DemoControls.Mode.HEALTHY);}
    @Autowired DemoControls controls;
    @Test void failureRejectsBeforeCommitAndRecoveryPreservesDedupe() throws Exception {
        var before=controls.snapshot().getBody();
        try(var http=HttpClient.newHttpClient()) {
            assertThat(send(http,"PUT","/api/v1/demo/mode?value=UNAVAILABLE",null).statusCode()).isEqualTo(200);
            assertThat(send(http,"POST","/api/v1/reservations",payload(1)).statusCode()).isEqualTo(503);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM receiver_inbox",Long.class)).isZero();
            assertThat(store.effectCount()).isZero();
            assertThat(send(http,"GET","/actuator/health/readiness",null).statusCode()).isEqualTo(200);
            assertThat(send(http,"PUT","/api/v1/demo/mode?value=HEALTHY",null).statusCode()).isEqualTo(200);
            var first=send(http,"POST","/api/v1/reservations",payload(1));
            assertThat(first.statusCode()).isEqualTo(200);
            assertThat(new JsonMapper().readTree(send(http,"POST","/api/v1/reservations",payload(1)).body())).isEqualTo(new JsonMapper().readTree(first.body()));
            assertThat(send(http,"POST","/api/v1/reservations",payload(2)).statusCode()).isEqualTo(409);
            assertThat(store.effectCount()).isEqualTo(1);
            var snapshot=new JsonMapper().readTree(send(http,"GET","/api/v1/demo/mode",null).body());
            assertThat(snapshot.path("receivedRequests").asLong()).isEqualTo(before.receivedRequests()+4);
            assertThat(snapshot.path("rejectedRequests").asLong()).isEqualTo(before.rejectedRequests()+1);
            assertThat(snapshot.path("effectCount").asLong()).isEqualTo(1);
            assertThat(send(http,"PUT","/api/v1/demo/mode?value=OTHER",null).statusCode()).isEqualTo(400);
        }
    }
    @Test void disabledControllerCannotChangeMode() {
        var disabled=new DemoControls(new DemoServiceProperties(DemoServiceProperties.Role.INVENTORY,false),store);
        assertThatThrownBy(()->disabled.set(DemoControls.Mode.UNAVAILABLE)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatCode(disabled::beforeDelivery).doesNotThrowAnyException();
    }
    @Test void timeoutBeforeCommitLeavesNoEffectAndCanRecover() throws Exception {
        controls.set(DemoControls.Mode.TIMEOUT_BEFORE_COMMIT);
        try(var http=HttpClient.newHttpClient()) {
            assertThatThrownBy(()->boundedPost(http,"before-key")).isInstanceOf(HttpTimeoutException.class);
            assertThat(store.effectCount()).isZero();
            controls.set(DemoControls.Mode.HEALTHY);
            assertThat(boundedPost(http,"before-key").statusCode()).isEqualTo(200);
            Thread.sleep(1100); // Let the original request's fixed three-second delay finish.
            assertThat(store.effectCount()).isEqualTo(1);
        }
    }
    @Test void committedEffectSurvivesTimedOutResponseAndDuplicateReturnsPromptly() throws Exception {
        controls.set(DemoControls.Mode.COMMIT_THEN_TIMEOUT);
        try(var http=HttpClient.newHttpClient()) {
            assertThatThrownBy(()->boundedPost(http,"after-key")).isInstanceOf(HttpTimeoutException.class);
            assertThat(store.effectCount()).isEqualTo(1);
            var duplicate=boundedPost(http,"after-key");
            assertThat(duplicate.statusCode()).isEqualTo(200);
            assertThat(new JsonMapper().readTree(duplicate.body()).path("effectId").asString())
                .isEqualTo(jdbc.queryForObject("SELECT id::text FROM receiver_effects WHERE idempotency_key='after-key'",String.class));
            controls.set(DemoControls.Mode.HEALTHY);controls.set(DemoControls.Mode.COMMIT_THEN_TIMEOUT);
            assertThat(boundedPost(http,"after-key").statusCode()).isEqualTo(200);
            assertThat(store.effectCount()).isEqualTo(1);
        }
    }
    @Test void concurrentDuplicatesHaveOneTransactionWinnerAndOneDelayedResponse() throws Exception {
        controls.set(DemoControls.Mode.COMMIT_THEN_TIMEOUT);
        try(var http=HttpClient.newHttpClient();var executor=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks=new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for(int i=0;i<4;i++) tasks.add(executor.submit(()-> {
                try {return boundedPost(http,"concurrent-key").statusCode();}
                catch(HttpTimeoutException e) {return 0;}
            }));
            var results=new java.util.ArrayList<Integer>();
            for(var task:tasks) results.add(task.get(5,java.util.concurrent.TimeUnit.SECONDS));
            assertThat(results).containsExactlyInAnyOrder(0,200,200,200);
            assertThat(store.effectCount()).isEqualTo(1);
        }
    }
    private HttpResponse<String> boundedPost(HttpClient http,String key) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/reservations"))
            .timeout(java.time.Duration.ofSeconds(2)).header("Content-Type","application/json").header("Idempotency-Key",key)
            .POST(HttpRequest.BodyPublishers.ofString(payload(1))).build(),HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> send(HttpClient http,String method,String path,String body) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(java.time.Duration.ofSeconds(5));
        if(body!=null) request.header("Content-Type","application/json").header("Idempotency-Key","phase8-test-key");
        return http.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    private String payload(int quantity) {return "{\"orderId\":\"local-order\",\"items\":[{\"sku\":\"SKU-1\",\"quantity\":"+quantity+"}]}";}
}
