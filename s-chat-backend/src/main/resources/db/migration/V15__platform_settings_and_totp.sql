-- Super-admin feature switches (all OFF until a super admin turns them on), audit trail, and authenticator-app 2FA.
CREATE TABLE IF NOT EXISTS platform_settings (
    setting_key VARCHAR(64) PRIMARY KEY,
    enabled     BOOLEAN     NOT NULL DEFAULT FALSE,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_by  UUID
);

CREATE TABLE IF NOT EXISTS admin_audit_log (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_id   UUID         NOT NULL,
    action     VARCHAR(48)  NOT NULL,
    target     VARCHAR(120),
    detail     VARCHAR(255),
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_admin_audit_created ON admin_audit_log (created_at DESC);

CREATE TABLE IF NOT EXISTS user_totp (
    user_id         UUID PRIMARY KEY,
    secret_enc      TEXT        NOT NULL,          -- AES-GCM encrypted; never stored in clear
    enabled         BOOLEAN     NOT NULL DEFAULT FALSE,
    last_step       BIGINT      NOT NULL DEFAULT 0, -- blocks re-use of a code within its 30 s window
    backup_hashes   TEXT        NOT NULL DEFAULT '', -- comma-separated SHA-256 of unused backup codes
    failed_attempts INTEGER     NOT NULL DEFAULT 0,
    locked_until    TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    confirmed_at    TIMESTAMPTZ
);
