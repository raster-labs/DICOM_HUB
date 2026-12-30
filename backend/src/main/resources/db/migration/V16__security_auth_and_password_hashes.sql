-- =============================================================================
-- V16: Enterprise Spring Security Auth Hardening (BCrypt, Lockout, JWT Revocation)
-- =============================================================================

ALTER TABLE hub_users ADD COLUMN IF NOT EXISTS password_hash VARCHAR(255);
ALTER TABLE hub_users ADD COLUMN IF NOT EXISTS must_change_password BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE hub_users ADD COLUMN IF NOT EXISTS failed_login_attempts INTEGER NOT NULL DEFAULT 0;
ALTER TABLE hub_users ADD COLUMN IF NOT EXISTS locked_until TIMESTAMP WITH TIME ZONE;
ALTER TABLE hub_users ADD COLUMN IF NOT EXISTS auth_provider VARCHAR(32) NOT NULL DEFAULT 'LOCAL';
ALTER TABLE hub_users ADD COLUMN IF NOT EXISTS external_subject VARCHAR(255);

CREATE TABLE IF NOT EXISTS revoked_jwt_tokens (
    jti VARCHAR(64) PRIMARY KEY,
    site_id UUID NOT NULL REFERENCES sites(id),
    username VARCHAR(128) NOT NULL,
    revoked_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_revoked_jwt_site_exp ON revoked_jwt_tokens(site_id, expires_at);
