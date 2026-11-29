package org.relay.app.dispatch;

import org.relay.adapter.*;

/** Both built-in HTTP contracts acknowledge durable receiver acceptance with HTTP 200. */
public record HttpDeliveryAdapter(String id) implements DeliveryAdapter {
    public String version() { return "1"; }
    public Result deliver(PreparedRequest request, Transport transport) throws Exception {
        int status = transport.send(request);
        var outcome = status == 200 ? Outcome.ACKNOWLEDGED
                : status == 408 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504
                ? Outcome.RETRYABLE : Outcome.TERMINAL;
        return new Result(outcome, status);
    }
}
