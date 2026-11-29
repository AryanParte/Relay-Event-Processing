package org.relay.app.dispatch;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import com.sun.net.httpserver.HttpServer;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.relay.app.intake.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.Testcontainers;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

/** Real worker + PostgreSQL + TCP fault proxy. Receiver transaction semantics are tested in demo-services. */
@org.testcontainers.junit.jupiter.Testcontainers
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(properties={"relay.dispatch.enabled=true","relay.retry.base-ms=300","relay.retry.cap-ms=500",
    "relay.retry.max-attempts=8","relay.retry.cycle-ms=60000","relay.dispatch.breaker-open-ms=500"})
class NetworkFaultIntegrationTest {
    static final Map<String,AtomicInteger> REQUESTS=new ConcurrentHashMap<>();
    static final Set<String> EFFECTS=ConcurrentHashMap.newKeySet();
    static final ExecutorService EXECUTOR=Executors.newVirtualThreadPerTaskExecutor();
    static final HttpServer RECEIVER=receiver();
    @Container static final PostgreSQLContainer DB=new PostgreSQLContainer("postgres@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71");
    @Container static final ToxiproxyContainer TOXI=toxiproxy();
    static Proxy proxy;
    static synchronized String proxyUrl() {
        try {
            if(proxy==null) proxy=new ToxiproxyClient(TOXI.getHost(),TOXI.getControlPort())
                .createProxy("inventory","0.0.0.0:8666","host.testcontainers.internal:"+RECEIVER.getAddress().getPort());
            return "http://"+TOXI.getHost()+":"+TOXI.getMappedPort(8666);
        } catch(Exception e) {throw new IllegalStateException(e);}
    }
    static ToxiproxyContainer toxiproxy() {
        Testcontainers.exposeHostPorts(RECEIVER.getAddress().getPort());
        return new ToxiproxyContainer("ghcr.io/shopify/toxiproxy@sha256:9378ed52a28bc50edc1350f936f518f31fa95f0d15917d6eb40b8e376d1a214e");
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);
        r.add("relay.inventory-url",NetworkFaultIntegrationTest::proxyUrl);
        r.add("relay.notifications-url",()->"http://127.0.0.1:"+RECEIVER.getAddress().getPort());
    }
    @Autowired EventIntakeService intake;
    @Autowired EventStore store;
    @Autowired JdbcTemplate jdbc;
    @Test void downstreamLatencyAfterReceiverEffectIsUnknownThenDeduplicatedOnRetry() throws Exception {
        var toxic=proxy.toxics().latency("delayed-response",ToxicDirection.DOWNSTREAM,3000);
        EventViews.Receipt receipt;
        try {
            receipt=submit();unknownAndHealthySibling(receipt);
            String key=store.delivery(inventory(receipt)).idempotencyKey();
            assertThat(EFFECTS).contains(key);
        } finally {toxic.remove();}
        recovered(receipt);
        assertThat(REQUESTS.get(store.delivery(inventory(receipt)).idempotencyKey()).get()).isGreaterThanOrEqualTo(2);
    }
    @Test void disconnectedDestinationRecoversWithoutBlockingHealthySibling() throws Exception {
        EventViews.Receipt receipt;
        proxy.disable();
        try {receipt=submit();unknownAndHealthySibling(receipt);}
        finally {proxy.enable();}
        recovered(receipt);
    }
    void unknownAndHealthySibling(EventViews.Receipt receipt) {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(()-> {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.delivery_attempts WHERE delivery_id=? AND outcome='UNKNOWN'",Integer.class,inventory(receipt))).isPositive();
            assertThat(store.receipt(receipt.eventId(),false).deliveries().stream().filter(d->d.destinationId().equals("notifications")).findFirst().orElseThrow().status()).isEqualTo("DELIVERED");
        });
    }
    void recovered(EventViews.Receipt receipt) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(()->assertThat(store.receipt(receipt.eventId(),false).status()).isEqualTo("DELIVERED"));
        var outcomes=jdbc.queryForList("SELECT outcome FROM relay.delivery_attempts WHERE delivery_id=? ORDER BY ordinal",String.class,inventory(receipt));
        assertThat(outcomes.getFirst()).isEqualTo("UNKNOWN");assertThat(outcomes.getLast()).isEqualTo("ACKNOWLEDGED");
        for(var d:receipt.deliveries()) assertThat(EFFECTS).contains(store.delivery(d.deliveryId()).idempotencyKey());
    }
    UUID inventory(EventViews.Receipt receipt) {return receipt.deliveries().stream().filter(d->d.destinationId().equals("inventory")).findFirst().orElseThrow().deliveryId();}
    EventViews.Receipt submit() {
        String id="network-"+UUID.randomUUID();
        return intake.accept(("""
            {"specversion":"1.0","id":"%s","source":"urn:relay:test:network","type":"dev.relay.order.created.v1",
             "datacontenttype":"application/json","dataschema":"urn:relay:schema:order-created:1",
             "data":{"orderId":"%s","customerId":"customer","items":[{"sku":"SKU","quantity":1}]}}
            """).formatted(id,id).getBytes(StandardCharsets.UTF_8));
    }
    static HttpServer receiver() {
        try {
            var server=HttpServer.create(new InetSocketAddress("0.0.0.0",0),0);server.setExecutor(EXECUTOR);
            server.createContext("/",exchange->{
                try {
                    exchange.getRequestBody().readAllBytes();
                    String key=exchange.getRequestHeaders().getFirst("Idempotency-Key");
                    REQUESTS.computeIfAbsent(key,k->new AtomicInteger()).incrementAndGet();EFFECTS.add(key);
                    byte[] body="{}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
                } finally {exchange.close();}
            });server.start();return server;
        } catch(Exception e) {throw new ExceptionInInitializerError(e);}
    }
    @AfterAll static void close() {RECEIVER.stop(0);EXECUTOR.shutdownNow();}
}
