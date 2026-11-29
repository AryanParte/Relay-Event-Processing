package org.relay.example;
import org.junit.jupiter.api.Test;
import org.relay.adapter.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
class AuditAdapterTest {
 @Test void extensionUsesOnlyThePublicContractAndOneTransportCall() throws Exception {
    var calls=new AtomicInteger();
    var request=new PreparedRequest("POST","/audit","application/json",Map.of("Idempotency-Key","original"),new byte[]{123,125});
    var result=new AuditAdapter().deliver(request, actual->{calls.incrementAndGet();assertThat(actual).isSameAs(request);return 204;});
    assertThat(result.outcome()).isEqualTo(DeliveryAdapter.Outcome.ACKNOWLEDGED);
    assertThat(calls.get()).isEqualTo(1);
 }
 @Test void failureDoesNotRetryOrAcknowledge() throws Exception {
    var calls=new AtomicInteger();
    var request=new PreparedRequest("POST","/audit","application/json",Map.of(),new byte[]{123,125});
    assertThat(new AuditAdapter().deliver(request,r->{calls.incrementAndGet();return 503;}).outcome()).isEqualTo(DeliveryAdapter.Outcome.TERMINAL);
    assertThat(calls.get()).isEqualTo(1);
 }
}
