CREATE TABLE receiver_inbox (
    idempotency_key text PRIMARY KEY CHECK (octet_length(idempotency_key) BETWEEN 1 AND 256),
    fingerprint bytea NOT NULL,
    result jsonb NOT NULL,
    accepted_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE receiver_effects (
    id uuid PRIMARY KEY,
    idempotency_key text NOT NULL UNIQUE REFERENCES receiver_inbox(idempotency_key),
    payload jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
