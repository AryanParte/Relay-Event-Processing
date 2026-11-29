-- Phase 1 only. Event and delivery tables are introduced with durable intake.
CREATE TABLE platform_metadata (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    platform_name text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO platform_metadata (singleton, platform_name) VALUES (true, 'Relay');
