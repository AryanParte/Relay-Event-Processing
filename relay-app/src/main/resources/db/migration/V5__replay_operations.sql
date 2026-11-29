CREATE TABLE relay.replay_operations (
    request_id uuid PRIMARY KEY,
    delivery_id uuid NOT NULL REFERENCES relay.deliveries(id),
    expected_cycle integer NOT NULL CHECK (expected_cycle > 0),
    resulting_cycle integer NOT NULL CHECK (resulting_cycle = expected_cycle + 1),
    accepted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    cycle_deadline timestamptz NOT NULL,
    max_attempts integer NOT NULL CHECK (max_attempts > 0),
    UNIQUE (delivery_id, resulting_cycle)
);
ALTER TABLE relay.delivery_history ADD COLUMN replay_request_id uuid REFERENCES relay.replay_operations(request_id);
CREATE INDEX replay_delivery_history ON relay.replay_operations(delivery_id, resulting_cycle);
CREATE INDEX delivery_search ON relay.deliveries(created_at DESC, id DESC);
CREATE INDEX delivery_status_search ON relay.deliveries(status, created_at DESC, id DESC);
