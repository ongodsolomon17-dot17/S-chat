-- Group chat parity: replies, edits, reactions, read tracking, duplicate-proof sends.
ALTER TABLE chat_group_messages ADD COLUMN IF NOT EXISTS reply_to_message_id UUID;
ALTER TABLE chat_group_messages ADD COLUMN IF NOT EXISTS edited_at TIMESTAMPTZ;
ALTER TABLE chat_group_messages ADD COLUMN IF NOT EXISTS client_msg_id VARCHAR(64);
CREATE UNIQUE INDEX IF NOT EXISTS uq_group_client_msg ON chat_group_messages (sender_id, client_msg_id) WHERE client_msg_id IS NOT NULL;

-- "Read up to here" per member: drives unread counts and "read by".
ALTER TABLE chat_group_members ADD COLUMN IF NOT EXISTS last_read_at TIMESTAMPTZ;

CREATE TABLE IF NOT EXISTS group_message_reactions (
    message_id    UUID        NOT NULL,
    user_id       UUID        NOT NULL,
    reaction_type VARCHAR(16) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (message_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_group_react_msg ON group_message_reactions (message_id);
