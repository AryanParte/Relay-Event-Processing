-- Observational context is separate from frozen identity-affecting request data.
ALTER TABLE relay.events ADD COLUMN trace_parent text, ADD COLUMN trace_state text;
ALTER TABLE relay.deliveries ADD COLUMN cycle_trace_parent text, ADD COLUMN cycle_trace_state text;
ALTER TABLE relay.delivery_attempts ADD COLUMN trace_id varchar(32), ADD COLUMN span_id varchar(16);
ALTER TABLE relay.replay_operations ADD COLUMN trace_id varchar(32);
