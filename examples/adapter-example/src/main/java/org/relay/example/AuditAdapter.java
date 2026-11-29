package org.relay.example;
import org.relay.adapter.*;
/** An independent adapter contract: audit receiver acknowledges with 204. */
public final class AuditAdapter implements DeliveryAdapter {
    public String id() {return "audit-webhook";}
    public String version() {return "1";}
    public Result deliver(PreparedRequest request,Transport transport) throws Exception {
        int status=transport.send(request);
        return new Result(status==204?Outcome.ACKNOWLEDGED:Outcome.TERMINAL,status);
    }
}
