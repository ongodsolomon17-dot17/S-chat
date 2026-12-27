-- One row per signed-in device. The refresh token's jti is stored only as a SHA-256 hash.
CREATE TABLE IF NOT EXISTS user_sessions (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id          UUID         NOT NULL,
    current_jti_hash VARCHAR(64)  NOT NULL,
    prev_jti_hash    VARCHAR(64),
    rotated_at       TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_used_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at       TIMESTAMPTZ  NOT NULL,
    device_label     VARCHAR(120) NOT NULL DEFAULT 'Unknown device',
    ip_masked        VARCHAR(64),
    revoked_at       TIMESTAMPTZ,
    revoked_reason   VARCHAR(32)
);
CREATE INDEX IF NOT EXISTS idx_user_sessions_user ON user_sessions (user_id, revoked_at, expires_at);
