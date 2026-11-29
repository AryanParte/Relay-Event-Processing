CREATE TABLE fixture_foundation (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    stage TEXT NOT NULL CHECK (stage = 'foundation'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO fixture_foundation (id, stage) VALUES (1, 'foundation');
