ALTER TABLE deliveries ADD COLUMN claim_token uuid;
ALTER TABLE deliveries ADD COLUMN lease_until timestamptz;
ALTER TABLE deliveries ADD COLUMN cycle integer NOT NULL DEFAULT 1 CHECK (cycle > 0);
ALTER TABLE deliveries ADD COLUMN cycle_deadline timestamptz NOT NULL DEFAULT (CURRENT_TIMESTAMP + interval '10 minutes');
ALTER TABLE deliveries ADD COLUMN attempts_reserved integer NOT NULL DEFAULT 0 CHECK (attempts_reserved >= 0);
ALTER TABLE deliveries ADD COLUMN max_attempts integer NOT NULL DEFAULT 5 CHECK (max_attempts > 0);
CREATE TABLE delivery_attempts (
    id uuid PRIMARY KEY,
    delivery_id uuid NOT NULL REFERENCES deliveries(id),
    cycle integer NOT NULL,
    ordinal integer NOT NULL,
    reserved_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    finished_at timestamptz,
    outcome text NOT NULL DEFAULT 'RESERVED',
    http_status integer,
    UNIQUE(delivery_id, cycle, ordinal)
);
CREATE TABLE delivery_history (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    delivery_id uuid NOT NULL REFERENCES deliveries(id),
    cycle integer NOT NULL,
    claim_token uuid,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    kind text NOT NULL,
    status text NOT NULL
);
-- Phase 3 had no owner tokens. Preserve uncertainty rather than inventing attempts.
INSERT INTO delivery_history(delivery_id,cycle,kind,status)
 SELECT id,cycle,'LEGACY_UNOWNED_RECOVERY','PENDING' FROM deliveries WHERE status='IN_FLIGHT';
UPDATE deliveries SET status='PENDING',last_outcome='UNKNOWN' WHERE status='IN_FLIGHT';
ALTER TABLE deliveries ADD CONSTRAINT delivery_ownership CHECK (
 (status='IN_FLIGHT' AND claim_token IS NOT NULL AND lease_until IS NOT NULL)
 OR (status<>'IN_FLIGHT' AND claim_token IS NULL AND lease_until IS NULL));
CREATE INDEX deliveries_expiring_lease ON deliveries(lease_until,id) WHERE status='IN_FLIGHT';
CREATE INDEX deliveries_expiring_cycle ON deliveries(cycle_deadline,id) WHERE status IN ('PENDING','RETRY_WAIT','IN_FLIGHT');
CREATE INDEX delivery_history_lookup ON delivery_history(delivery_id,id);
