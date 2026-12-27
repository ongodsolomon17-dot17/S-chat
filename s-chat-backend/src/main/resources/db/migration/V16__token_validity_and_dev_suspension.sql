-- M1: access tokens are checked against the account's current state (with a short cache), so suspensions, deletions,
-- password changes and role changes take effect within seconds, survive restarts and work across instances.
ALTER TABLE app_users  ADD COLUMN IF NOT EXISTS tokens_valid_after TIMESTAMPTZ;
ALTER TABLE developers ADD COLUMN IF NOT EXISTS tokens_valid_after TIMESTAMPTZ;
ALTER TABLE developers ADD COLUMN IF NOT EXISTS suspended_at       TIMESTAMPTZ;
ALTER TABLE developers ADD COLUMN IF NOT EXISTS suspended_reason   VARCHAR(200);
