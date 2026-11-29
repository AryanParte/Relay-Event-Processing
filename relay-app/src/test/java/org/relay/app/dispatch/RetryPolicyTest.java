package org.relay.app.dispatch;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.time.format.DateTimeFormatter;
import static org.assertj.core.api.Assertions.*;
class RetryPolicyTest {
 final RetryPolicy policy=new RetryPolicy(1000,8000,5,600000);
 final Instant now=Instant.parse("2026-11-28T12:00:00Z"),deadline=now.plusSeconds(600);
 @Test void fullJitterDoublesAndCapsDeterministically() {
   for(int attempt=1;attempt<=8;attempt++) {
     long ceiling=Math.min(8000,1000L << (attempt-1));
     var low=policy.decide("RETRYABLE",attempt,10,now,deadline,null,()->0);
     var middle=policy.decide("RETRYABLE",attempt,10,now,deadline,null,()->.5);
     var high=policy.decide("RETRYABLE",attempt,10,now,deadline,null,()->.999999);
     assertThat(low.due()).isEqualTo(now);
     assertThat(Duration.between(now,middle.due()).toMillis()).isEqualTo((long)((ceiling+1)*.5));
     assertThat(high.due()).isBetween(now,now.plusMillis(ceiling));
   }
 }
 @Test void deltaAndDateRetryAfterNeverShortenDelay() {
   assertThat(policy.decide("RETRYABLE",1,5,now,deadline,"5",()->.9).due()).isEqualTo(now.plusSeconds(5));
   String date=DateTimeFormatter.RFC_1123_DATE_TIME.format(now.plusSeconds(30).atZone(ZoneOffset.UTC));
   assertThat(policy.decide("RETRYABLE",1,5,now,deadline,date,()->0).due()).isEqualTo(now.plusSeconds(30));
 }
 @Test void invalidPastAndZeroRetryAfterUseJitter() {
   for(String value:new String[]{"invalid","-1","0","Sat, 28 Nov 2026 11:00:00 GMT"})
    assertThat(policy.decide("RETRYABLE",1,5,now,deadline,value,()->.5).due()).isEqualTo(now.plusMillis(500));
 }
 @Test void longServerDelaysTerminateRatherThanRetryEarly() {
   for(String value:new String[]{"600","9999999999999999999999999999999999999999","9".repeat(200)})
    assertThat(policy.decide("RETRYABLE",1,5,now,deadline,value,()->0).reason()).isEqualTo("RETRY_EXCEEDS_DEADLINE");
 }
 @Test void budgetsAndPermanentErrorsAreTerminalButLastAllowedSuccessWorks() {
   assertThat(policy.decide("UNKNOWN",5,5,now,deadline,null).reason()).isEqualTo("ATTEMPTS_EXHAUSTED");
   assertThat(policy.decide("TERMINAL",1,5,now,deadline,"1").status()).isEqualTo("DEAD_LETTER");
   assertThat(policy.decide("ACKNOWLEDGED",5,5,now,deadline,null).status()).isEqualTo("DELIVERED");
   assertThat(policy.decide("RETRYABLE",1,5,deadline,deadline,null).reason()).isEqualTo("CYCLE_EXPIRED");
 }
 @Test void invalidConfigurationFailsStartup() {
   assertThatThrownBy(()->new RetryPolicy(0,8000,5,600000)).isInstanceOf(IllegalArgumentException.class);
   assertThatThrownBy(()->new RetryPolicy(1000,500,5,600000)).isInstanceOf(IllegalArgumentException.class);
 }
}
