-- Bound current-login deletion by provider session without scanning all BFF sessions.
CREATE INDEX bff_session_oidc_session_idx
    ON bff_session (issuer, oidc_session_id)
    WHERE oidc_session_id IS NOT NULL;
