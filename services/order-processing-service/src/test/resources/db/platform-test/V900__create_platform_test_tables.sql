-- Test-only tables. Only the platform tests add this folder to the Flyway locations.
CREATE SCHEMA platform_test;
CREATE TABLE platform_test.jpa_row (id uuid PRIMARY KEY, label text NOT NULL);
CREATE TABLE platform_test.sql_row (
    id uuid PRIMARY KEY,
    label text NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now()
);
-- Longer than the 5 s statement limit of a request. The context starts only if this succeeds.
SELECT pg_sleep(5.5);
-- A migration connection still has a lock limit.
CREATE TABLE platform_test.migration_limits AS
    SELECT current_setting('lock_timeout') AS lock_timeout, current_setting('statement_timeout') AS statement_timeout;
