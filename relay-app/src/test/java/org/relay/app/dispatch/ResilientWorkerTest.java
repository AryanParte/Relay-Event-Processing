package org.relay.app.dispatch;

import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.relay.app.intake.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties={"relay.dispatch.enabled=true","relay.retry.base-ms=100","relay.retry.cap-ms=200",
    "relay.retry.max-attempts=8","relay.retry.cycle-ms=30000","relay.dispatch.breaker-open-ms=500"})
class ResilientWorkerTest {
    @Container static final PostgreSQLContainer DB=new PostgreSQLContainer("postgres@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71");
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final Map<String,AtomicInteger> CALLS=new ConcurrentHashMap<>();
    static final AtomicBoolean failing=new AtomicBoolean();
    static volatile CountDownLatch slowGate=new CountDownLatch(0);
    static final HttpServer SERVER=server();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);
        r.add("relay.inventory-url",()->"http://127.0.0.1:"+SERVER.getAddress().getPort());
        r.add("relay.notifications-url",()->"http://127.0.0.1:"+SERVER.getAddress().getPort());
    }
    @Autowired EventIntakeService intake;
    @Autowired EventStore store;
    @Autowired DeliveryWorker worker;
    @Autowired JdbcTemplate jdbc;
    @BeforeEach void reset() {
        await().atMost(Duration.ofSeconds(10)).until(()->worker.snapshot().stream().allMatch(d->(int)d.get("inFlight")==0));
        breaker().reset();failing.set(false);slowGate=new CountDownLatch(0);
    }
    @AfterAll static void closeServer() {SERVER.stop(0);}
    CircuitBreaker breaker() {
        var destinations=(Map<?,?>)ReflectionTestUtils.getField(worker,"destinations");
        return (CircuitBreaker)ReflectionTestUtils.getField(destinations.get("inventory"),"breaker");
    }
    EventViews.Receipt submit(String mode) {
        String id=mode+"-"+UUID.randomUUID();
        return intake.accept(("""
            {"specversion":"1.0","id":"%s","source":"urn:worker:test","type":"dev.relay.order.created.v1",
             "datacontenttype":"application/json","dataschema":"urn:relay:schema:order-created:1",
             "data":{"orderId":"%s","customerId":"customer","items":[{"sku":"SKU","quantity":1}]}}
            """).formatted(id,id).getBytes(StandardCharsets.UTF_8));
    }
    UUID inventory(EventViews.Receipt receipt) {return receipt.deliveries().stream().filter(d->d.destinationId().equals("inventory")).findFirst().orElseThrow().deliveryId();}
    void delivered(EventViews.Receipt receipt) {await().atMost(Duration.ofSeconds(20)).untilAsserted(()->assertThat(store.receipt(receipt.eventId(),false).status()).isEqualTo("DELIVERED"));}
    @Test void transient503AndTimeoutRecoverWithDurableAttempts() {
        for(String mode:List.of("transient","timeout")) {
            var receipt=submit(mode);delivered(receipt);
            var outcomes=jdbc.queryForList("SELECT outcome FROM relay.delivery_attempts WHERE delivery_id=? ORDER BY ordinal",String.class,inventory(receipt));
            assertThat(outcomes).containsExactly(mode.equals("timeout")?"UNKNOWN":"RETRYABLE","ACKNOWLEDGED");
        }
    }
    @Test void throttlingWaitsAndDoesNotCountAsBreakerFailure() {
        var receipt=submit("throttle");delivered(receipt);
        var times=jdbc.queryForList("SELECT reserved_at FROM relay.delivery_attempts WHERE delivery_id=? ORDER BY ordinal",java.sql.Timestamp.class,inventory(receipt));
        assertThat(Duration.between(times.get(0).toInstant(),times.get(1).toInstant())).isGreaterThanOrEqualTo(Duration.ofSeconds(1));
        assertThat(breaker().getMetrics().getNumberOfFailedCalls()).isZero();
    }
    @Test void permanentErrorIsTerminalWithoutRepeatedDispatch() {
        var receipt=submit("permanent");
        await().atMost(Duration.ofSeconds(10)).untilAsserted(()->assertThat(store.delivery(inventory(receipt)).status()).isEqualTo("DEAD_LETTER"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.delivery_attempts WHERE delivery_id=?",Integer.class,inventory(receipt))).isEqualTo(1);
        assertThat(breaker().getMetrics().getNumberOfFailedCalls()).isZero();
    }
    @Test void slowInventoryDoesNotHoldHealthyNotificationsOrExceedLocalCapacity() {
        slowGate=new CountDownLatch(1);var receipts=new ArrayList<EventViews.Receipt>();
        try {
            for(int i=0;i<4;i++) receipts.add(submit("slow"));
            await().atMost(Duration.ofMillis(1700)).untilAsserted(()-> {
                for(var receipt:receipts) assertThat(store.receipt(receipt.eventId(),false).deliveries().stream()
                    .filter(d->d.destinationId().equals("notifications")).findFirst().orElseThrow().status()).isEqualTo("DELIVERED");
            });
            var inventory=worker.snapshot().stream().filter(d->d.get("destinationId").equals("inventory")).findFirst().orElseThrow();
            assertThat((int)inventory.get("inFlight")).isLessThanOrEqualTo(2);
            assertThat((long)inventory.get("capacityDeferrals")).isPositive();
        } finally {slowGate.countDown();}
        receipts.forEach(this::delivered);
    }
    @Test void openCircuitDefersWithoutReservationAndHalfOpenAllowsOneProbe() {
        breaker().transitionToOpenState();
        var receipt=submit("healthy");
        await().atMost(Duration.ofSeconds(5)).untilAsserted(()->assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM relay.delivery_history WHERE delivery_id=? AND kind='CIRCUIT_OPEN'",Integer.class,inventory(receipt))).isPositive());
        assertThat(jdbc.queryForObject("SELECT attempts_reserved FROM relay.deliveries WHERE id=?",Integer.class,inventory(receipt))).isZero();
        breaker().transitionToHalfOpenState();assertThat(breaker().tryAcquirePermission()).isTrue();
        assertThat(breaker().tryAcquirePermission()).isFalse();breaker().releasePermission();
        delivered(receipt);assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
    @Test void actualFailuresOpenBreakerAndRecoveryClosesIt() {
        failing.set(true);var receipts=new ArrayList<EventViews.Receipt>();
        try {
            for(int i=0;i<4;i++) receipts.add(submit("circuit"));
            await().atMost(Duration.ofSeconds(8)).untilAsserted(()->assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.OPEN));
        } finally {failing.set(false);}
        receipts.forEach(this::delivered);assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
    @Test @Order(Integer.MAX_VALUE)
    void shutdownStopsClaimsAndDrainsActiveExchange() {
        slowGate=new CountDownLatch(1);var receipt=submit("slow");
        await().atMost(Duration.ofSeconds(5)).until(()->CALLS.getOrDefault("i"+receipt.id(),new AtomicInteger()).get()>0);
        Thread.startVirtualThread(()->{try {Thread.sleep(200);}catch(InterruptedException ignored){}finally {slowGate.countDown();}});
        worker.stop();
        assertThat(worker.isRunning()).isFalse();
        assertThat(worker.snapshot()).allSatisfy(d->assertThat((int)d.get("inFlight")).isZero());
        assertThat(store.delivery(inventory(receipt)).status()).isEqualTo("DELIVERED");
        var pending=submit("healthy");worker.tick();
        assertThat(store.delivery(inventory(pending)).status()).isEqualTo("PENDING");
    }
    private static HttpServer server() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/",exchange->{
                try {
                    var body=JSON.readTree(exchange.getRequestBody().readAllBytes());
                    boolean inventory=exchange.getRequestURI().getPath().contains("reservations");
                    String order=(inventory?body:body.path("data")).path("orderId").asString();
                    int n=CALLS.computeIfAbsent((inventory?"i":"n")+order,k->new AtomicInteger()).incrementAndGet();
                    int status=200;
                    if(inventory) {
                        if(order.startsWith("slow")) slowGate.await(5,TimeUnit.SECONDS);
                        if(order.startsWith("timeout") && n==1) Thread.sleep(2500);
                        if(order.startsWith("transient") && n==1) status=503;
                        if(order.startsWith("permanent")) status=400;
                        if(order.startsWith("circuit") && failing.get()) status=503;
                        if(order.startsWith("throttle") && n==1) {status=429;exchange.getResponseHeaders().add("Retry-After","1");}
                    }
                    byte[] response="{}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,response.length);exchange.getResponseBody().write(response);
                } catch(Exception ignored) {} finally {exchange.close();}
            });server.start();return server;
        } catch(Exception error) {throw new ExceptionInInitializerError(error);}
    }
}
