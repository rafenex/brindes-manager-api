ALTER TABLE app_users
    ADD COLUMN email_confirmed BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN email_confirmed_at TIMESTAMP,
    ADD COLUMN failed_login_attempts INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN lockout_level INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN locked_until TIMESTAMP;

UPDATE app_users
SET email_confirmed_at = created_at
WHERE email_confirmed = TRUE AND email_confirmed_at IS NULL;

CREATE TABLE user_invitations (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(160) NOT NULL,
    company_id BIGINT NOT NULL REFERENCES companies(id),
    role VARCHAR(30) NOT NULL CHECK (role IN ('ADMIN', 'USER')),
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    status VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'REVOKED')),
    invited_by_user_id BIGINT NOT NULL REFERENCES app_users(id),
    created_at TIMESTAMP NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    accepted_at TIMESTAMP,
    revoked_at TIMESTAMP
);

CREATE INDEX idx_user_invitations_email_created ON user_invitations (LOWER(email), created_at DESC);
CREATE INDEX idx_user_invitations_company_created ON user_invitations (company_id, created_at DESC);
CREATE INDEX idx_user_invitations_status ON user_invitations (status);

CREATE TABLE login_ip_attempts (
    id BIGSERIAL PRIMARY KEY,
    ip_address VARCHAR(64) NOT NULL UNIQUE,
    failed_attempts INTEGER NOT NULL DEFAULT 0,
    window_started_at TIMESTAMP NOT NULL,
    locked_until TIMESTAMP,
    updated_at TIMESTAMP NOT NULL
);
