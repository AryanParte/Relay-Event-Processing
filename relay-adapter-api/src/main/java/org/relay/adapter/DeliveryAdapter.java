package org.relay.adapter;

/** One attempt only. The runtime owns addresses, deadlines, persistence and scheduling. */
public interface DeliveryAdapter {
    String id();
    String version();
    Result deliver(PreparedRequest request, Transport transport) throws Exception;
    interface Transport { int send(PreparedRequest request) throws Exception; }
    enum Outcome { ACKNOWLEDGED, RETRYABLE, TERMINAL }
    record Result(Outcome outcome, int httpStatus) {}
}
