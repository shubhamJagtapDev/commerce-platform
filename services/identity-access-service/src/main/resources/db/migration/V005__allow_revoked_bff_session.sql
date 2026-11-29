SET LOCAL lock_timeout = '3s';
SET LOCAL statement_timeout = '10s';

ALTER TABLE bff_session
    DROP CONSTRAINT bff_session_status_check,
    ADD CONSTRAINT bff_session_status_check CHECK (status IN ('ACTIVE', 'REVOKED')) NOT VALID;
