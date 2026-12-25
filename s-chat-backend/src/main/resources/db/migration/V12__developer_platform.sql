-- Developer platform: S-Chat as an OTP provider. Codes are delivered as DMs from the system sender.
CREATE TABLE IF NOT EXISTS developers (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email                 VARCHAR(255) NOT NULL,
    password_hash         VARCHAR(100) NOT NULL,
    display_name          VARCHAR(80)  NOT NULL,
    enabled               BOOLEAN      NOT NULL DEFAULT TRUE,
    failed_login_attempts INTEGER      NOT NULL DEFAULT 0,
    locked_until          TIMESTAMPTZ,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_login_at         TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_developers_email ON developers (lower(email));

CREATE TABLE IF NOT EXISTS otp_api_keys (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    developer_id UUID         NOT NULL REFERENCES developers(id) ON DELETE CASCADE,
    app_name     VARCHAR(60)  NOT NULL,
    key_prefix   VARCHAR(24)  NOT NULL,
    key_hash     VARCHAR(64)  NOT NULL,
    daily_limit  INTEGER      NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_otp_api_keys_hash ON otp_api_keys (key_hash);
CREATE INDEX IF NOT EXISTS idx_otp_api_keys_dev ON otp_api_keys (developer_id, created_at DESC);

CREATE TABLE IF NOT EXISTS dm_otp_requests (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    api_key_id   UUID        NOT NULL REFERENCES otp_api_keys(id) ON DELETE CASCADE,
    developer_id UUID        NOT NULL,
    user_id      UUID        NOT NULL,
    purpose      VARCHAR(32) NOT NULL,
    code_hash    VARCHAR(64) NOT NULL,
    attempts     INTEGER     NOT NULL DEFAULT 0,
    message_id   UUID,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at   TIMESTAMPTZ NOT NULL,
    verified_at  TIMESTAMPTZ,
    scrubbed_at  TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS idx_dmotp_key_created  ON dm_otp_requests (api_key_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_dmotp_key_user     ON dm_otp_requests (api_key_id, user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_dmotp_user_created ON dm_otp_requests (user_id, created_at DESC);
