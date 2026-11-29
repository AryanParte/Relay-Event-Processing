package org.relay.app.dispatch;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import static org.assertj.core.api.Assertions.*;

@Testcontainers
@SpringBootTest
class DeliveryLedgerTest {
    @Container static final PostgreSQLContainer DB=new PostgreSQLContainer("postgres@sha256:0115267ab5a509022df9319c77be365cef335adb71556c75f60f5360ee247e71");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",DB::getJdbcUrl);r.add("spring.datasource.username",DB::getUsername);r.add("spring.datasource.password",DB::getPassword);
    }
    @Autowired DeliveryLedger ledger;
    @Autowired JdbcTemplate jdbc;
    static final Set<String> SUPPORTED=Set.of("inventory:inventory-rest:1");
    @BeforeEach void clean() {jdbc.execute("TRUNCATE relay.delivery_history,relay.delivery_attempts,relay.deliveries,relay.events CASCADE");}
    UUID seed() {
        UUID event=UUID.randomUUID(),delivery=UUID.randomUUID();
        jdbc.update("INSERT INTO relay.events(id,source,producer_id,type,schema_uri,schema_version,envelope) VALUES (?,'urn:test',?,'test','urn:test','1','{}')",event,event.toString());
        jdbc.update("""
            INSERT INTO relay.deliveries(id,event_id,destination_id,adapter_id,adapter_version,route_version,transform_version,
                request_method,request_path,request_content_type,request_headers,request_body,idempotency_key)
            VALUES (?,?,'inventory','inventory-rest','1','1','1','POST','/api/v1/reservations','application/json','{}',?,?)
            """,delivery,event,new byte[]{123,125},delivery.toString());
        return delivery;
    }
    void expire(UUID id) {jdbc.update("UPDATE relay.deliveries SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",id);}
    String state(UUID id) {return jdbc.queryForObject("SELECT status FROM relay.deliveries WHERE id=?",String.class,id);}
    int reservations(UUID id) {return jdbc.queryForObject("SELECT attempts_reserved FROM relay.deliveries WHERE id=?",Integer.class,id);}

    @Test void competingClaimsHaveOneOwner() throws Exception {
        UUID id=seed();
        try(var pool=Executors.newFixedThreadPool(8)) {
            var start=new CountDownLatch(1);var tasks=new ArrayList<Future<Optional<DeliveryLedger.Claim>>>();
            for(int i=0;i<8;i++) tasks.add(pool.submit(()->{start.await();return ledger.claim("inventory");}));
            start.countDown();int count=0;
            for(var task:tasks) if(task.get(10,TimeUnit.SECONDS).isPresent()) count++;
            assertThat(count).isEqualTo(1);assertThat(state(id)).isEqualTo("IN_FLIGHT");
        }
    }
    @Test void concurrentReservationsConsumeOneSlotAndOneAttempt() throws Exception {
        UUID id=seed();var claim=ledger.claim("inventory").orElseThrow();
        try(var pool=Executors.newFixedThreadPool(4)) {
            var tasks=new ArrayList<Future<Boolean>>();
            for(int i=0;i<4;i++) tasks.add(pool.submit(()->ledger.reserve(claim)));
            int count=0;for(var task:tasks) if(task.get(10,TimeUnit.SECONDS)) count++;
            assertThat(count).isEqualTo(1);assertThat(reservations(id)).isEqualTo(1);
        }
    }
    @Test void crashBeforeReservationRecoversWithoutConsumingAttempt() {
        UUID id=seed();var old=ledger.claim("inventory").orElseThrow();expire(id);
        assertThat(ledger.reserve(old)).isFalse();assertThat(ledger.recover(SUPPORTED)).isEqualTo(1);
        var fresh=ledger.claim("inventory").orElseThrow();assertThat(fresh.token()).isNotEqualTo(old.token());
        assertThat(reservations(id)).isZero();assertThat(ledger.reserve(old)).isFalse();
        assertThat(ledger.complete(old,"ACKNOWLEDGED",200)).isFalse();
        assertThat(ledger.reserve(fresh)).isTrue();assertThat(ledger.complete(fresh,"ACKNOWLEDGED",200)).isTrue();
        assertThat(state(id)).isEqualTo("DELIVERED");
    }
    @Test void reservedCrashBecomesUnknownAndRetainsStableRequest() {
        UUID id=seed();var old=ledger.claim("inventory").orElseThrow();assertThat(ledger.reserve(old)).isTrue();expire(id);
        assertThat(ledger.complete(old,"ACKNOWLEDGED",200)).isFalse();ledger.recover(SUPPORTED);
        assertThat(jdbc.queryForObject("SELECT outcome FROM relay.delivery_attempts WHERE id=?",String.class,old.token())).isEqualTo("UNKNOWN");
        assertThat(state(id)).isEqualTo("RETRY_WAIT");
        jdbc.update("UPDATE relay.deliveries SET next_attempt_at=clock_timestamp() WHERE id=?",id);
        var fresh=ledger.claim("inventory").orElseThrow();assertThat(fresh.request().body()).isEqualTo(old.request().body());
        assertThat(ledger.reserve(fresh)).isTrue();assertThat(ledger.complete(old,"ACKNOWLEDGED",200)).isFalse();
        assertThat(ledger.complete(fresh,"ACKNOWLEDGED",200)).isTrue();assertThat(reservations(id)).isEqualTo(2);
        assertThat(ledger.complete(fresh,"TERMINAL",400)).isFalse();assertThat(state(id)).isEqualTo("DELIVERED");
    }
    @Test void budgetAndDeadlineBoundRepeatedCrashRecovery() {
        UUID id=seed();jdbc.update("UPDATE relay.deliveries SET max_attempts=1 WHERE id=?",id);
        var claim=ledger.claim("inventory").orElseThrow();ledger.reserve(claim);expire(id);ledger.recover(SUPPORTED);
        assertThat(state(id)).isEqualTo("DEAD_LETTER");assertThat(ledger.claim("inventory")).isEmpty();
        UUID other=seed();jdbc.update("UPDATE relay.deliveries SET cycle_deadline=clock_timestamp()-interval '1 second' WHERE id=?",other);
        ledger.recover(SUPPORTED);assertThat(state(other)).isEqualTo("DEAD_LETTER");
    }
    @Test void completionRequiresReservationCycleAndUnexpiredOwnership() {
        UUID id=seed();var claim=ledger.claim("inventory").orElseThrow();
        assertThat(ledger.complete(claim,"ACKNOWLEDGED",200)).isFalse();
        var wrong=new DeliveryLedger.Claim(id,claim.token(),claim.cycle()+1,claim.destination(),claim.adapter(),claim.request());
        assertThat(ledger.reserve(wrong)).isFalse();assertThat(ledger.reserve(claim)).isTrue();
        jdbc.update("UPDATE relay.deliveries SET cycle_deadline=clock_timestamp()-interval '1 second' WHERE id=?",id);
        assertThat(ledger.complete(claim,"ACKNOWLEDGED",200)).isFalse();ledger.recover(SUPPORTED);
        assertThat(state(id)).isEqualTo("DEAD_LETTER");
    }
    @Test void missingConfigurationTerminatesEvenFutureDueWorkAndExpiredClaims() {
        UUID id=seed();jdbc.update("UPDATE relay.deliveries SET next_attempt_at=clock_timestamp()+interval '1 hour' WHERE id=?",id);
        assertThat(ledger.claim("inventory")).isEmpty();ledger.recover(Set.of());assertThat(state(id)).isEqualTo("DEAD_LETTER");
        UUID other=seed();var claim=ledger.claim("inventory").orElseThrow();ledger.reserve(claim);
        assertThat(ledger.recover(Set.of())).isZero();expire(other);ledger.recover(Set.of());
        assertThat(state(other)).isEqualTo("DEAD_LETTER");
        assertThat(jdbc.queryForObject("SELECT last_outcome FROM relay.deliveries WHERE id=?",String.class,other)).isEqualTo("CONFIGURATION_ERROR");
    }
    @Test void futureSchedulesArePreservedByMaintenanceAndClaiming() {
        UUID id=seed();jdbc.update("UPDATE relay.deliveries SET next_attempt_at=clock_timestamp()+interval '1 minute',status='RETRY_WAIT' WHERE id=?",id);
        var before=jdbc.queryForMap("SELECT next_attempt_at FROM relay.deliveries WHERE id=?",id);
        assertThat(ledger.recover(SUPPORTED)).isZero();assertThat(ledger.claim("inventory")).isEmpty();
        assertThat(jdbc.queryForMap("SELECT next_attempt_at FROM relay.deliveries WHERE id=?",id)).isEqualTo(before);
    }
    @Test void reservationAndCompletionRollbackWithAuditFailure() {
        UUID id=seed();var claim=ledger.claim("inventory").orElseThrow();
        jdbc.execute("CREATE FUNCTION relay.reject_history() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test audit failure'; END $$");
        jdbc.execute("CREATE TRIGGER reject_history BEFORE INSERT ON relay.delivery_history FOR EACH ROW EXECUTE FUNCTION relay.reject_history()");
        try {assertThatThrownBy(()->ledger.reserve(claim)).isInstanceOf(RuntimeException.class);assertThat(reservations(id)).isZero();}
        finally {jdbc.execute("DROP TRIGGER reject_history ON relay.delivery_history");jdbc.execute("DROP FUNCTION relay.reject_history()");}
        assertThat(ledger.reserve(claim)).isTrue();
        jdbc.execute("CREATE FUNCTION relay.reject_history() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test audit failure'; END $$");
        jdbc.execute("CREATE TRIGGER reject_history BEFORE INSERT ON relay.delivery_history FOR EACH ROW EXECUTE FUNCTION relay.reject_history()");
        try {assertThatThrownBy(()->ledger.complete(claim,"ACKNOWLEDGED",200)).isInstanceOf(RuntimeException.class);assertThat(state(id)).isEqualTo("IN_FLIGHT");}
        finally {jdbc.execute("DROP TRIGGER reject_history ON relay.delivery_history");jdbc.execute("DROP FUNCTION relay.reject_history()");}
        assertThat(ledger.complete(claim,"ACKNOWLEDGED",200)).isTrue();
    }
    @Test void retryAfterIsPersistedAndPreventsEarlyClaimThenSuccessPreservesHistory() {
        UUID id=seed();var claim=ledger.claim("inventory").orElseThrow();ledger.reserve(claim);
        var before=jdbc.queryForObject("SELECT clock_timestamp()",java.sql.Timestamp.class).toInstant();
        assertThat(ledger.complete(claim,"RETRYABLE",429,"5")).isTrue();
        assertThat(state(id)).isEqualTo("RETRY_WAIT");
        assertThat(jdbc.queryForObject("SELECT next_attempt_at FROM relay.deliveries WHERE id=?",java.sql.Timestamp.class,id).toInstant()).isAfterOrEqualTo(before.plusSeconds(5));
        assertThat(ledger.claim("inventory")).isEmpty();assertThat(reservations(id)).isEqualTo(1);
        jdbc.update("UPDATE relay.deliveries SET next_attempt_at=clock_timestamp() WHERE id=?",id);
        var scheduled=jdbc.queryForObject("SELECT next_attempt_at FROM relay.deliveries WHERE id=?",java.sql.Timestamp.class,id);
        var next=ledger.claim("inventory").orElseThrow();ledger.reserve(next);ledger.complete(next,"ACKNOWLEDGED",200);
        assertThat(jdbc.queryForObject("SELECT next_attempt_at FROM relay.deliveries WHERE id=?",java.sql.Timestamp.class,id)).isEqualTo(scheduled);
        assertThat(state(id)).isEqualTo("DELIVERED");
        assertThat(jdbc.queryForList("SELECT outcome FROM relay.delivery_attempts WHERE delivery_id=? ORDER BY ordinal",String.class,id)).containsExactly("RETRYABLE","ACKNOWLEDGED");
    }
    @Test void circuitDeferralSpendsNoBudgetAndCannotSuppressDeadline() {
        UUID id=seed();var claim=ledger.claim("inventory").orElseThrow();
        assertThat(ledger.defer(claim,"CIRCUIT_OPEN",1000)).isTrue();
        assertThat(reservations(id)).isZero();assertThat(state(id)).isEqualTo("RETRY_WAIT");
        assertThat(ledger.reserve(claim)).isFalse();
        jdbc.update("UPDATE relay.deliveries SET cycle_deadline=clock_timestamp()-interval '1 second' WHERE id=?",id);
        ledger.recover(SUPPORTED);assertThat(state(id)).isEqualTo("DEAD_LETTER");
    }
    @Test void retryAfterBeyondDeadlineAndPermanentFailuresTerminateImmediately() {
        UUID id=seed();var claim=ledger.claim("inventory").orElseThrow();ledger.reserve(claim);
        ledger.complete(claim,"RETRYABLE",503,"999999");assertThat(state(id)).isEqualTo("DEAD_LETTER");
        UUID other=seed();var second=ledger.claim("inventory").orElseThrow();ledger.reserve(second);
        ledger.complete(second,"TERMINAL",400,"1");assertThat(state(other)).isEqualTo("DEAD_LETTER");
    }
    @Test void deferralAfterReservationIsRejectedAndRetryCommitRollsBackOnAuditError() {
        UUID id=seed();var claim=ledger.claim("inventory").orElseThrow();ledger.reserve(claim);
        assertThat(ledger.defer(claim,"CIRCUIT_OPEN",1000)).isFalse();
        jdbc.execute("CREATE FUNCTION relay.reject_retry_history() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test'; END $$");
        jdbc.execute("CREATE TRIGGER reject_retry_history BEFORE INSERT ON relay.delivery_history FOR EACH ROW EXECUTE FUNCTION relay.reject_retry_history()");
        try {assertThatThrownBy(()->ledger.complete(claim,"RETRYABLE",503,"5")).isInstanceOf(RuntimeException.class);assertThat(state(id)).isEqualTo("IN_FLIGHT");}
        finally {jdbc.execute("DROP TRIGGER reject_retry_history ON relay.delivery_history");jdbc.execute("DROP FUNCTION relay.reject_retry_history()");}
        assertThat(ledger.complete(claim,"RETRYABLE",503,"5")).isTrue();assertThat(state(id)).isEqualTo("RETRY_WAIT");
    }

}
