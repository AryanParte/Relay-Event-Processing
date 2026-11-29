package org.relay.app.intake;

import tools.jackson.databind.node.ObjectNode;

/** Per-request parsed input; no generated timestamp or identity is inserted into the envelope. */
public record ParsedEvent(String source, String producerId, ObjectNode envelope,
                          String json, String semanticJson) {}
