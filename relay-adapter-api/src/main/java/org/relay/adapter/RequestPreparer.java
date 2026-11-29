package org.relay.adapter;

/**
 * Pure preparation of a validated canonical event into a request snapshot.
 * Implementations must be deterministic and must not perform I/O or schedule delivery.
 */
public interface RequestPreparer {
    String id();
    String version();
    PreparedRequest prepare(String normalizedEventJson);
}
