-- Isolated Testcontainers credentials; these are never used by the local Compose stack.
CREATE ROLE relay_intake_app LOGIN PASSWORD 'intake_test_password';
CREATE SCHEMA relay AUTHORIZATION relay_intake_app;
