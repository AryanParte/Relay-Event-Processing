package org.relay.app.dispatch;
import org.junit.jupiter.api.Test;
import org.relay.adapter.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
class HttpDeliveryAdapterTest {
 @Test void acknowledgementAndFailureClassificationNeverRetries() throws Exception {
   var request=new PreparedRequest("POST","/test","application/json",Map.of(),new byte[]{123,125});
   for(String id:new String[]{"inventory-rest","json-webhook"}) {
     var adapter=new HttpDeliveryAdapter(id);
     for(int status:new int[]{200,202,302,400,409,429,503}) {
       var calls=new AtomicInteger();
       var result=adapter.deliver(request,r->{assertThat(r).isSameAs(request);calls.incrementAndGet();return status;});
       assertThat(calls.get()).isEqualTo(1);
       assertThat(result.outcome()).isEqualTo(status==200?DeliveryAdapter.Outcome.ACKNOWLEDGED:
         status==429 || status==503?DeliveryAdapter.Outcome.RETRYABLE:DeliveryAdapter.Outcome.TERMINAL);
     }
   }
 }
}
