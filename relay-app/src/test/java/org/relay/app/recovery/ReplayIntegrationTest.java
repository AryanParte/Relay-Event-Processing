package org.relay.app.recovery;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.relay.app.dispatch.DeliveryLedger;
import org.relay.app.intake.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReplayIntegrationTest {
    @Container static final PostgreSQLContainer DB=new PostgreSQLContainer("postgres@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);
    }
    @Autowired ReplayService replay;
    @Autowired DeliveryLedger ledger;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @LocalServerPort int port;
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    static final Set<String> SUPPORTED=Set.of("inventory:inventory-rest:1");
    @AfterAll static void close() {HTTP.close();}
    @BeforeEach void clean() {jdbc.execute("TRUNCATE relay.delivery_history,relay.delivery_attempts,relay.deliveries,relay.events CASCADE");}
    UUID seed(String state) {
        UUID event=UUID.randomUUID(),delivery=UUID.randomUUID();
        jdbc.update("INSERT INTO relay.events(id,source,producer_id,type,schema_uri,schema_version,envelope) VALUES (?,'urn:test',?,'test','urn:test','1','{}')",event,event.toString());
        jdbc.update("""
            INSERT INTO relay.deliveries(id,event_id,destination_id,adapter_id,adapter_version,route_version,transform_version,
                request_method,request_path,request_content_type,request_headers,request_body,idempotency_key,status)
            VALUES (?,?,'inventory','inventory-rest','1','original-route','original-transform','POST','/api/v1/reservations','application/json',
                '{"Idempotency-Key":"frozen"}',?, ?,?)
            """,delivery,event,"{\"orderId\":\"unchanged\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),delivery.toString(),state);
        return delivery;
    }
    String state(UUID id) {return jdbc.queryForObject("SELECT status FROM relay.deliveries WHERE id=?",String.class,id);}
    Map<String,Object> frozen(UUID id) {return jdbc.queryForMap("""
        SELECT event_id,destination_id,adapter_id,adapter_version,route_version,transform_version,
            request_method,request_path,request_content_type,request_headers,encode(request_body,'hex') AS body,idempotency_key
        FROM relay.deliveries WHERE id=?
        """,id);}
    HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+path)).timeout(Duration.ofSeconds(10)).GET().build(),HttpResponse.BodyHandlers.ofString());
    }
    HttpResponse<String> post(UUID id,String body) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/api/v1/deliveries/"+id+"/replays"))
            .timeout(Duration.ofSeconds(10)).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    String command(UUID request,int cycle) {return "{\"requestId\":\""+request+"\",\"expectedCycle\":"+cycle+"}";}
    JsonNode body(HttpResponse<String> response) {return json.readTree(response.body());}

    @Test void responseLossRetryAfterSuccessReturnsExactPersistedReceiptAndPreservesSibling() throws Exception {
        UUID id=seed("DEAD_LETTER"),sibling=seed("DELIVERED"),request=UUID.randomUUID();
        jdbc.update("UPDATE relay.deliveries SET destination_id='notifications',event_id=(SELECT event_id FROM relay.deliveries WHERE id=?) WHERE id=?",id,sibling);
        var original=frozen(id);var siblingBefore=jdbc.queryForMap("SELECT * FROM relay.deliveries WHERE id=?",sibling);
        var first=post(id,command(request,1));assertThat(first.statusCode()).isEqualTo(202);
        var claim=ledger.claim("inventory").orElseThrow();assertThat(claim.cycle()).isEqualTo(2);
        assertThat(ledger.reserve(claim)).isTrue();assertThat(ledger.complete(claim,"ACKNOWLEDGED",200)).isTrue();
        var repeated=post(id,command(request,1));assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(repeated.body()).isEqualTo(first.body());assertThat(repeated.headers().firstValue("cache-control")).contains("no-store");
        assertThat(state(id)).isEqualTo("DELIVERED");assertThat(frozen(id)).isEqualTo(original);
        // Compare byte arrays separately: JDBC map equality uses reference equality for bytea.
        var siblingAfter=jdbc.queryForMap("SELECT * FROM relay.deliveries WHERE id=?",sibling);
        assertThat((byte[])siblingAfter.remove("request_body")).isEqualTo((byte[])siblingBefore.remove("request_body"));
        assertThat(siblingAfter).isEqualTo(siblingBefore);
        assertThat(post(id,command(UUID.randomUUID(),2)).statusCode()).isEqualTo(409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.replay_operations",Integer.class)).isEqualTo(1);
    }
    @Test void simultaneousDistinctCommandsStartOnlyOneCycle() throws Exception {
        UUID id=seed("DEAD_LETTER");
        var results=race(()->{try {replay.replay(id,UUID.randomUUID(),1);return 202;}catch(ApiException e){return e.status();}},8);
        assertThat(results.stream().filter(s->s==202).count()).isEqualTo(1);
        assertThat(results.stream().filter(s->s==409).count()).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT cycle FROM relay.deliveries WHERE id=?",Integer.class,id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.delivery_history WHERE kind='REPLAY_ACCEPTED'",Integer.class)).isEqualTo(1);
    }
    @Test void simultaneousIdenticalCommandsShareReceipt() throws Exception {
        UUID id=seed("DEAD_LETTER"),request=UUID.randomUUID();
        var results=race(()->replay.replay(id,request,1),8);
        assertThat(results.stream().filter(r->!r.duplicate()).count()).isEqualTo(1);
        assertThat(results.stream().map(ReplayService.Result::receipt).distinct().count()).isEqualTo(1);
    }
    @Test void globalRequestIdentityConflictsAcrossDeliveriesAndCycles() throws Exception {
        UUID a=seed("DEAD_LETTER"),b=seed("DEAD_LETTER"),request=UUID.randomUUID();
        var next=new java.util.concurrent.atomic.AtomicInteger();
        var results=race(()->{try {replay.replay(next.getAndIncrement()==0?a:b,request,1);return "ACCEPTED";}catch(ApiException e){return e.code();}},2);
        assertThat(results).containsExactlyInAnyOrder("ACCEPTED","REPLAY_ID_CONFLICT");
        UUID winner=jdbc.queryForObject("SELECT delivery_id FROM relay.replay_operations WHERE request_id=?",UUID.class,request);
        assertThatThrownBy(()->replay.replay(winner,request,2)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("REPLAY_ID_CONFLICT"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.deliveries WHERE status='DEAD_LETTER'",Integer.class)).isEqualTo(1);
    }
    @Test void oldWorkerCannotReserveCompleteOrDeferAfterReplay() {
        UUID id=seed("PENDING");var old=ledger.claim("inventory").orElseThrow();assertThat(ledger.reserve(old)).isTrue();
        jdbc.update("UPDATE relay.deliveries SET cycle_deadline=clock_timestamp()-interval '1 second' WHERE id=?",id);
        ledger.recover(SUPPORTED);assertThat(state(id)).isEqualTo("DEAD_LETTER");
        var result=replay.replay(id,UUID.randomUUID(),1);
        assertThat(result.receipt().maxAttempts()).isEqualTo(5);
        assertThat(result.receipt().cycleDeadline()).isAfter(result.receipt().acceptedAt());
        var fresh=ledger.claim("inventory").orElseThrow();
        assertThat(ledger.reserve(old)).isFalse();assertThat(ledger.complete(old,"ACKNOWLEDGED",200)).isFalse();
        assertThat(ledger.defer(old,"CIRCUIT_OPEN",1000)).isFalse();
        assertThat(ledger.reserve(fresh)).isTrue();assertThat(ledger.complete(fresh,"ACKNOWLEDGED",200)).isTrue();
        assertThat(jdbc.queryForList("SELECT cycle FROM relay.delivery_attempts ORDER BY cycle",Integer.class)).containsExactly(1,2);
        assertThat(jdbc.queryForObject("SELECT outcome FROM relay.delivery_attempts WHERE id=?",String.class,old.token())).isEqualTo("UNKNOWN");
    }
    @Test void staleCycleAndActiveStatesRejectWithoutPersistingOperation() {
        UUID id=seed("DEAD_LETTER");
        assertThatThrownBy(()->replay.replay(id,UUID.randomUUID(),2)).isInstanceOf(ApiException.class);
        for(String state:List.of("PENDING","RETRY_WAIT","DELIVERED")) {
            jdbc.update("UPDATE relay.deliveries SET status=? WHERE id=?",state,id);
            assertThatThrownBy(()->replay.replay(id,UUID.randomUUID(),1)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("REPLAY_NOT_ELIGIBLE"));
        }
        jdbc.update("UPDATE relay.deliveries SET status='PENDING' WHERE id=?",id);ledger.claim("inventory").orElseThrow();
        assertThatThrownBy(()->replay.replay(id,UUID.randomUUID(),1)).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.replay_operations",Integer.class)).isZero();
    }
    @Test void auditFailureRollsBackOperationAndCycleAndSameCommandCanBeRetried() {
        UUID id=seed("DEAD_LETTER"),request=UUID.randomUUID();
        jdbc.execute("ALTER TABLE relay.delivery_history ADD CONSTRAINT reject_replay_test CHECK (kind <> 'REPLAY_ACCEPTED')");
        try {
            assertThatThrownBy(()->replay.replay(id,request,1)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(state(id)).isEqualTo("DEAD_LETTER");
            assertThat(jdbc.queryForObject("SELECT cycle FROM relay.deliveries WHERE id=?",Integer.class,id)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.replay_operations",Integer.class)).isZero();
        } finally {jdbc.execute("ALTER TABLE relay.delivery_history DROP CONSTRAINT reject_replay_test");}
        assertThat(replay.replay(id,request,1).duplicate()).isFalse();
    }
    @Test void historicalVersionsAreRetainedAndMissingAdapterReturnsToDeadLetter() {
        UUID id=seed("DEAD_LETTER");jdbc.update("UPDATE relay.deliveries SET adapter_version='retired' WHERE id=?",id);
        var before=frozen(id);var result=replay.replay(id,UUID.randomUUID(),1);
        ledger.recover(SUPPORTED);assertThat(state(id)).isEqualTo("DEAD_LETTER");assertThat(frozen(id)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT last_outcome FROM relay.deliveries WHERE id=?",String.class,id)).isEqualTo("CONFIGURATION_ERROR");
        assertThat(replay.replay(id,result.receipt().requestId(),1).receipt()).isEqualTo(result.receipt());
    }
    @Test void historyPagesExposeAllCyclesAndLinkedReplayAudit() throws Exception {
        UUID id=seed("PENDING");
        for(int cycle=1;cycle<=3;cycle++) {
            var claim=ledger.claim("inventory").orElseThrow();ledger.reserve(claim);ledger.complete(claim,"TERMINAL",400);
            if(cycle<3) replay.replay(id,UUID.randomUUID(),cycle);
        }
        var first=body(get("/api/v1/deliveries/"+id+"/history?limit=1"));
        assertThat(first.path("pagination").path("attemptsHasMore").asBoolean()).isTrue();
        assertThat(first.path("pagination").path("replaysHasMore").asBoolean()).isTrue();
        assertThat(first.path("attempts").get(0).path("cycle").asInt()).isEqualTo(1);
        var last=body(get("/api/v1/deliveries/"+id+"/history?limit=1&attemptOffset=2&replayOffset=1"));
        assertThat(last.path("attempts").get(0).path("cycle").asInt()).isEqualTo(3);
        assertThat(last.path("pagination").path("attemptsHasMore").asBoolean()).isFalse();
        assertThat(last.path("replays").get(0).path("resulting_cycle").asInt()).isEqualTo(3);
        var ids=new HashSet<Long>();int replayLinks=0;
        for(int offset=0;;offset++) {
            var page=body(get("/api/v1/deliveries/"+id+"/history?limit=1&historyOffset="+offset));
            for(var entry:page.path("history")) {
                assertThat(ids.add(entry.path("id").asLong())).isTrue();
                if(entry.path("kind").asString().equals("REPLAY_ACCEPTED")) {assertThat(entry.path("replay_request_id").isString()).isTrue();replayLinks++;}
            }
            if(!page.path("pagination").path("historyHasMore").asBoolean()) break;
        }
        assertThat(ids).hasSize(11);assertThat(replayLinks).isEqualTo(2);
    }
    @Test void deliverySearchFiltersAndDeterministicPagination() throws Exception {
        var ids=new HashSet<UUID>();for(int i=0;i<3;i++) ids.add(seed("DEAD_LETTER"));seed("DELIVERED");
        jdbc.update("UPDATE relay.deliveries SET created_at='2026-01-01T00:00:00Z'");
        var first=body(get("/api/v1/deliveries?status=DEAD_LETTER&destinationId=inventory&limit=2"));
        assertThat(first.path("items").size()).isEqualTo(2);assertThat(first.path("hasMore").asBoolean()).isTrue();
        var second=body(get("/api/v1/deliveries?status=DEAD_LETTER&limit=2&offset=2"));
        assertThat(second.path("items").size()).isEqualTo(1);assertThat(second.path("hasMore").asBoolean()).isFalse();
        for(var page:List.of(first,second)) for(var item:page.path("items")) assertThat(ids.remove(UUID.fromString(item.path("deliveryId").asString()))).isTrue();
        assertThat(ids).isEmpty();
        String event=first.path("items").get(0).path("eventId").asString();
        assertThat(body(get("/api/v1/deliveries?eventId="+event)).path("items").size()).isEqualTo(1);
        assertThat(body(get("/api/v1/deliveries?destinationId=removed-destination")).path("items").isEmpty()).isTrue();
    }
    @Test void invalidCommandsQueriesAndMissingDeliveryHaveStructuredErrors() throws Exception {
        UUID id=seed("DEAD_LETTER"),request=UUID.randomUUID();
        for(String invalid:List.of("{}","[]",command(request,0),command(request,-1),command(request,Integer.MAX_VALUE),
            "{\"requestId\":\"x\",\"expectedCycle\":1}","{\"requestId\":\""+request+"\",\"expectedCycle\":1.5}",
            command(request,1)+"{}",command(request,1).replace("}",",\"expectedCycle\":2}"),command(request,1).replace("}",",\"extra\":true}"))) {
            var response=post(id,invalid);assertThat(response.statusCode()).as(invalid).isEqualTo(400);assertThat(body(response).has("code")).isTrue();
        }
        assertThat(post(id," ".repeat(1025)).statusCode()).isEqualTo(413);
        assertThat(post(UUID.randomUUID(),command(request,1)).statusCode()).isEqualTo(404);
        for(String query:List.of("limit=0","limit=101","offset=-1","status=invalid","eventId=invalid","destinationId=%27"))
            assertThat(get("/api/v1/deliveries?"+query).statusCode()).isEqualTo(400);
        assertThat(get("/api/v1/deliveries/"+id+"/history?historyOffset=-1").statusCode()).isEqualTo(400);
        assertThat(get("/api/v1/deliveries/"+UUID.randomUUID()+"/history").statusCode()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM relay.replay_operations",Integer.class)).isZero();
    }
    private static <T> List<T> race(Callable<T> task,int count) throws Exception {
        try(var pool=Executors.newFixedThreadPool(count)) {
            var start=new CountDownLatch(1);var tasks=new ArrayList<Future<T>>();
            for(int i=0;i<count;i++) tasks.add(pool.submit(()->{start.await();return task.call();}));start.countDown();
            var result=new ArrayList<T>();for(var future:tasks) result.add(future.get(15,TimeUnit.SECONDS));return result;
        }
    }
}
