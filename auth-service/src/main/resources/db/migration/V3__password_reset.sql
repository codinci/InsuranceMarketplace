-- Password reset (ADR-030). One row per user, so a new request replaces the previous link. Only the SHA-256 hash of the
-- token is stored, and the row is deleted when the token is used.
CREATE TABLE password_reset_tokens (
    user_id     UUID PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    token_hash  VARCHAR(64) NOT NULL UNIQUE,
    expires_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL
);

-- Counts password changes. A refresh token carries the count its login was checked against, so a new password ends every
-- earlier login, including one that was being issued at the same moment.
ALTER TABLE users ADD COLUMN password_version INTEGER NOT NULL DEFAULT 0;
ALTER TABLE refresh_tokens ADD COLUMN password_version INTEGER NOT NULL DEFAULT 0;
