-- Developer email verification / password reset codes, and user-side control over verification-code DMs.
ALTER TABLE developers ADD COLUMN IF NOT EXISTS email_verified BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS developer_email_codes (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    developer_id UUID        NOT NULL REFERENCES developers(id) ON DELETE CASCADE,
    kind         VARCHAR(8)  NOT NULL,            -- VERIFY | RESET
    code_hash    VARCHAR(64) NOT NULL,
    attempts     INTEGER     NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at   TIMESTAMPTZ NOT NULL,
    consumed_at  TIMESTAMPTZ,
    CONSTRAINT ck_dev_code_kind CHECK (kind IN ('VERIFY', 'RESET'))
);
CREATE INDEX IF NOT EXISTS idx_dev_codes_dev ON developer_email_codes (developer_id, kind, created_at DESC);

-- A person can block one developer's apps (keys can be re-created, so we block the developer, not the key).
CREATE TABLE IF NOT EXISTS user_blocked_developers (
    user_id      UUID        NOT NULL,
    developer_id UUID        NOT NULL,
    app_name     VARCHAR(60) NOT NULL,
    blocked_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, developer_id)
);

-- Master switch: "let apps verify me with S-Chat".
ALTER TABLE app_users ADD COLUMN IF NOT EXISTS otp_dm_enabled BOOLEAN NOT NULL DEFAULT TRUE;
