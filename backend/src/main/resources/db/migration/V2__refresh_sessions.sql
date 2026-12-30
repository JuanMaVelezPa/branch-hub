-- Server-side refresh sessions: one row per login, one token row per renewal.
-- Only the SHA-256 of each refresh token is stored.

CREATE TABLE iam_refresh_session (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES iam_user (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,   -- created_at + 30 days, never extended
    revoked_at TIMESTAMPTZ,
    revoked_reason VARCHAR(20)         -- LOGOUT, REUSE, USER_DISABLED
);

CREATE TABLE iam_refresh_token (
    id UUID PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES iam_refresh_session (id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL UNIQUE,   -- SHA-256, hex
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    used_at TIMESTAMPTZ
);

CREATE INDEX iam_refresh_session_user_idx ON iam_refresh_session (user_id);
CREATE INDEX iam_refresh_session_expires_at_idx ON iam_refresh_session (expires_at);
CREATE INDEX iam_refresh_token_session_idx ON iam_refresh_token (session_id);
