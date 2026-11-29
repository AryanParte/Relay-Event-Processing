CREATE TABLE events (
    id uuid PRIMARY KEY,
    source text NOT NULL CHECK (octet_length(source) BETWEEN 1 AND 1024),
    producer_id text NOT NULL CHECK (octet_length(producer_id) BETWEEN 1 AND 256),
    type text NOT NULL,
    schema_uri text NOT NULL,
    schema_version text NOT NULL,
    envelope jsonb NOT NULL CHECK (jsonb_typeof(envelope) = 'object'),
    accepted_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT events_producer_identity UNIQUE (source, producer_id)
);

CREATE TABLE deliveries (
    id uuid PRIMARY KEY,
    event_id uuid NOT NULL REFERENCES events(id),
    destination_id text NOT NULL,
    adapter_id text NOT NULL,
    adapter_version text NOT NULL,
    route_version text NOT NULL,
    transform_version text NOT NULL,
    request_method text NOT NULL,
    request_path text NOT NULL,
    request_content_type text NOT NULL,
    request_headers jsonb NOT NULL CHECK (jsonb_typeof(request_headers) = 'object'),
    request_body bytea NOT NULL,
    idempotency_key text NOT NULL UNIQUE,
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN
        ('PENDING', 'IN_FLIGHT', 'RETRY_WAIT', 'DELIVERED', 'DEAD_LETTER')),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    next_attempt_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT deliveries_event_destination UNIQUE (event_id, destination_id)
);

CREATE INDEX events_accepted_page ON events (accepted_at DESC, id DESC);
CREATE INDEX deliveries_due ON deliveries (destination_id, next_attempt_at, id)
    WHERE status IN ('PENDING', 'RETRY_WAIT');

COMMENT ON TABLE events IS 'Immutable accepted envelopes; source and producer_id identify retransmissions';
COMMENT ON TABLE deliveries IS 'Frozen per-destination delivery intent; phase 2 creates PENDING records only';
