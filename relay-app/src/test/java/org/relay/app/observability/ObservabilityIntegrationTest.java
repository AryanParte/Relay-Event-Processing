package org.relay.app.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.relay.app.dispatch.DeliveryLedger;
import org.relay.app.operations.OverviewStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "relay.admission.max-active-deliveries=2","relay.observability.refresh-ms=3600000"})
@Import(ObservabilityIntegrationTest.Config.class)
class ObservabilityIntegrationTest {
    @Container static final PostgreSQLContainer DB=new PostgreSQLContainer("postgres@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired RelayTelemetry telemetry;
    @Autowired DeliveryLedger ledger;
    @Autowired LedgerMetrics metrics;
    @Autowired MeterRegistry meters;
    @Autowired Recorder recorder;
    @Autowired JsonMapper json;
    @MockitoSpyBean OverviewStore overview;
    @LocalServerPort int port;
    static final HttpClient HTTP=HttpClient.newHttpClient();
    static final String ORIGINAL_TRACE="0123456789abcdef0123456789abcdef";
    @AfterAll static void close() {HTTP.close();}
    @BeforeEach void clean() {reset(overview);jdbc.execute("TRUNCATE relay.events CASCADE");recorder.spans.clear();}
    String event(String id) throws Exception {
        var node=json.readTree(Files.readString(Path.of("../examples/order-created.json")));
        ((tools.jackson.databind.node.ObjectNode)node).put("id",id).put("traceparent","00-"+ORIGINAL_TRACE+"-0123456789abcdef-01");
        return json.writeValueAsString(node);
    }
    HttpResponse<String> post(String path,String body,String type) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+path)).timeout(Duration.ofSeconds(10))
            .header("Content-Type",type).POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    JsonNode accept(String id) throws Exception {var response=post("/api/v1/events",event(id),"application/cloudevents+json");assertThat(response.statusCode()).as(response.body()).isEqualTo(202);return json.readTree(response.body());}
    UUID inventory(JsonNode receipt) {for(var d:receipt.path("deliveries")) if(d.path("destinationId").asString().equals("inventory")) return UUID.fromString(d.path("deliveryId").asString());throw new AssertionError();}
    void attempt(String outcome,int code) {
        var claim=ledger.claim("inventory").orElseThrow();
        try(var span=telemetry.attempt(claim)) {
            assertThat(ledger.reserve(claim)).isTrue();assertThat(ledger.dispatchStarted(claim)).isTrue();
            var builder=HttpRequest.newBuilder(URI.create("http://localhost/test"));telemetry.inject(builder);
            assertThat(builder.GET().build().headers().firstValue("traceparent")).contains(RelayTelemetry.carrier().get("traceparent"));
            boolean done=ledger.complete(claim,outcome,code);assertThat(done).isTrue();telemetry.completed(claim,outcome,1_000_000,done);
        }
    }
    @Test void durableContextRestoresAttemptParentAndPersistsTraceReferences(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        var receipt=accept("trace-intake");UUID delivery=inventory(receipt);
        String original=jdbc.queryForObject("SELECT trace_parent FROM relay.events",String.class);
        assertThat(original).startsWith("00-"+ORIGINAL_TRACE+"-");
        attempt("ACKNOWLEDGED",200);
        var row=jdbc.queryForMap("SELECT trace_id,span_id FROM relay.delivery_attempts WHERE delivery_id=?",delivery);
        assertThat(row.get("trace_id")).isEqualTo(ORIGINAL_TRACE);assertThat((String)row.get("span_id")).matches("[a-f0-9]{16}");
        var span=recorder.spans.stream().filter(s->s.getName().equals("relay.delivery.attempt")).findFirst().orElseThrow();
        assertThat(span.getParentSpanId()).isEqualTo(original.substring(36,52));
        assertThat(span.getTraceId()).isEqualTo(ORIGINAL_TRACE);
        assertThat(org.slf4j.MDC.get("deliveryId")).isNull();
        assertThat(output.getAll()).contains("\"transition\":\"RESERVED\"").doesNotContain("failed to append");
        assertThat(output.getAll().lines().filter(l->l.contains("\"transition\":\"COMPLETED\""))).anySatisfy(l-> {
            assertThat(l).contains("\"eventId\"","\"deliveryId\"","\"attemptId\"","\"traceId\"","\"spanId\"");
        });
    }
    @Test void replayStartsLinkedCycleAndOldAttemptContextRemainsInspectable() throws Exception {
        UUID delivery=inventory(accept("trace-replay"));attempt("TERMINAL",400);
        UUID request=UUID.randomUUID();
        var result=post("/api/v1/deliveries/"+delivery+"/replays","{\"requestId\":\""+request+"\",\"expectedCycle\":1}","application/json");
        assertThat(result.statusCode()).isEqualTo(202);
        var replaySpan=recorder.spans.stream().filter(s->s.getName().equals("relay.replay")).findFirst().orElseThrow();
        assertThat(replaySpan.getTraceId()).isNotEqualTo(ORIGINAL_TRACE);
        assertThat(replaySpan.getLinks()).anySatisfy(l->assertThat(l.getSpanContext().getTraceId()).isEqualTo(ORIGINAL_TRACE));
        attempt("ACKNOWLEDGED",200);
        assertThat(jdbc.queryForList("SELECT trace_id FROM relay.delivery_attempts ORDER BY cycle",String.class)).containsExactly(ORIGINAL_TRACE,replaySpan.getTraceId());
        assertThat(jdbc.queryForObject("SELECT trace_id FROM relay.replay_operations",String.class)).isEqualTo(replaySpan.getTraceId());
    }
    @Test void fullQueueRejectsNewIdentityAtomicallyButResolvesDuplicatesAndConflicts() throws Exception {
        accept("capacity-original");
        assertThat(post("/api/v1/events",event("capacity-original"),"application/cloudevents+json").statusCode()).isEqualTo(200);
        var rejected=post("/api/v1/events",event("capacity-new"),"application/cloudevents+json");
        assertThat(rejected.statusCode()).isEqualTo(503);assertThat(json.readTree(rejected.body()).path("code").asString()).isEqualTo("CAPACITY_EXCEEDED");
        assertThat(post("/api/v1/events",event("capacity-original").replace("customer-101","changed-customer"),"application/cloudevents+json").statusCode()).isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.events",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.deliveries",Integer.class)).isEqualTo(2);
    }
    @Test void concurrentDuplicateAdmissionStillResolvesAtCapacity() throws Exception {
        String body=event("concurrent-capacity");
        try(var pool=Executors.newFixedThreadPool(8)) {
            var tasks=new ArrayList<Future<Integer>>();var start=new CountDownLatch(1);
            for(int i=0;i<8;i++) tasks.add(pool.submit(()->{start.await();return post("/api/v1/events",body,"application/cloudevents+json").statusCode();}));start.countDown();
            var statuses=new ArrayList<Integer>();for(var task:tasks) statuses.add(task.get(15,TimeUnit.SECONDS));
            assertThat(statuses.stream().filter(c->c==202).count()).isEqualTo(1);assertThat(statuses.stream().filter(c->c==200).count()).isEqualTo(7);
        }
    }
    @Test void overviewIsDurableAndFailedRefreshDoesNotReportEmptyQueue() throws Exception {
        accept("overview");jdbc.update("UPDATE relay.deliveries SET created_at=clock_timestamp()-interval '30 seconds'");
        var view=overview.read();assertThat(view.eventCount()).isEqualTo(1);assertThat(view.activeCount()).isEqualTo(2);
        assertThat(view.oldestActiveAgeSeconds()).isGreaterThanOrEqualTo(29);
        metrics.refresh();assertThat(meters.get("relay.deliveries").tags("destination","inventory","status","PENDING").gauge().value()).isEqualTo(1);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("fixture")).when(overview).read();
        metrics.refresh();assertThat(meters.get("relay.ledger.available").gauge().value()).isZero();
        assertThat(meters.get("relay.deliveries").tags("destination","inventory","status","PENDING").gauge().value()).isNaN();
        reset(overview);metrics.refresh();assertThat(meters.get("relay.ledger.available").gauge().value()).isEqualTo(1);
        attempt("ACKNOWLEDGED",200);assertThat(overview.read().attemptCount()).isEqualTo(1);assertThat(overview.read().states().get("DELIVERED")).isEqualTo(1);
    }
    @Test void rolledBackTransitionsDoNotIncrementCommittedMetrics() throws Exception {
        accept("rollback-observation");var claim=ledger.claim("inventory").orElseThrow();
        double before=meters.find("relay.delivery.transitions").tags("destination","inventory","kind","RESERVED").counters().stream().mapToDouble(c->c.count()).sum();
        jdbc.execute("ALTER TABLE relay.delivery_history ADD CONSTRAINT reject_observed_reservation CHECK (kind<>'RESERVED')");
        try {assertThatThrownBy(()->ledger.reserve(claim)).isInstanceOf(org.springframework.dao.DataAccessException.class);}
        finally {jdbc.execute("ALTER TABLE relay.delivery_history DROP CONSTRAINT reject_observed_reservation");}
        double after=meters.find("relay.delivery.transitions").tags("destination","inventory","kind","RESERVED").counters().stream().mapToDouble(c->c.count()).sum();
        assertThat(after).isEqualTo(before);
    }
    @Test void relayMetricTagsContainNoEventDeliveryOrTraceIdentities() throws Exception {
        var receipt=accept("secret-producer-identity");attempt("ACKNOWLEDGED",200);metrics.refresh();
        for(var meter:meters.getMeters()) if(meter.getId().getName().startsWith("relay.")) {
            assertThat(meter.getId().getTags()).allSatisfy(t->{
                assertThat(t.getKey()).isIn("destination","status","kind","result","category","outcome","persisted","record","state");
                assertThat(t.getValue()).doesNotContain("secret-producer",ORIGINAL_TRACE,receipt.path("eventId").asString());
            });
        }
    }
    @TestConfiguration(proxyBeanMethods=false) static class Config {
        @Bean Recorder recorder() {return new Recorder();}
        @Bean(destroyMethod="close") @Primary OpenTelemetrySdk testTelemetry(Recorder recorder) {
            return OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(recorder)).build()).build();
        }
    }
    static class Recorder implements SpanExporter {
        final List<SpanData> spans=new CopyOnWriteArrayList<>();
        public CompletableResultCode export(Collection<SpanData> data) {spans.addAll(data);return CompletableResultCode.ofSuccess();}
        public CompletableResultCode flush() {return CompletableResultCode.ofSuccess();}
        public CompletableResultCode shutdown() {return CompletableResultCode.ofSuccess();}
    }
}
