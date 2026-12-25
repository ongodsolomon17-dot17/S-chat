-- Standalone OTP provider. Only keyed hashes are stored: of the destination (phone/email) and of the code.
CREATE TABLE IF NOT EXISTS otp_requests (
    id                 UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    channel            VARCHAR(12) NOT NULL,
    destination_hash   VARCHAR(64) NOT NULL,
    destination_masked VARCHAR(64) NOT NULL,
    purpose            VARCHAR(32) NOT NULL,
    code_hash          VARCHAR(64) NOT NULL,
    attempts           INTEGER     NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at         TIMESTAMPTZ NOT NULL,
    verified_at        TIMESTAMPTZ,
    consumed_at        TIMESTAMPTZ,
    CONSTRAINT ck_otp_channel CHECK (channel IN ('EMAIL', 'SMS', 'WHATSAPP'))
);
CREATE INDEX IF NOT EXISTS idx_otp_dest_created ON otp_requests (destination_hash, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_otp_expires ON otp_requests (expires_at);
