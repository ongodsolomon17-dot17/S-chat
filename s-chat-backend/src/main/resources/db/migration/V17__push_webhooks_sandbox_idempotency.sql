-- Sandbox (test) API keys
ALTER TABLE otp_api_keys    ADD COLUMN IF NOT EXISTS sandbox BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE dm_otp_requests ADD COLUMN IF NOT EXISTS test_identifier VARCHAR(70);

-- Web Push subscriptions (one per browser/device)
CREATE TABLE IF NOT EXISTS push_subscriptions (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID          NOT NULL,
    endpoint     TEXT          NOT NULL,
    p256dh       VARCHAR(128)  NOT NULL,
    auth         VARCHAR(64)   NOT NULL,
    user_agent   VARCHAR(200),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    last_used_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_push_endpoint ON push_subscriptions (endpoint);
CREATE INDEX IF NOT EXISTS idx_push_user ON push_subscriptions (user_id);

-- Developer webhooks (signed event callbacks)
CREATE TABLE IF NOT EXISTS developer_webhooks (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    developer_id    UUID          NOT NULL REFERENCES developers(id) ON DELETE CASCADE,
    url             VARCHAR(2048) NOT NULL,
    secret_enc      TEXT          NOT NULL,
    enabled         BOOLEAN       NOT NULL DEFAULT TRUE,
    failure_count   INTEGER       NOT NULL DEFAULT 0,
    last_status     INTEGER,
    last_attempt_at TIMESTAMPTZ,
    disabled_reason VARCHAR(120),
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_webhooks_dev ON developer_webhooks (developer_id);

-- M4: a client retry of the same message (after a lost ack) must not create a duplicate
ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS client_msg_id VARCHAR(64);
CREATE UNIQUE INDEX IF NOT EXISTS uq_chat_client_msg ON chat_messages (sender_id, client_msg_id) WHERE client_msg_id IS NOT NULL;
