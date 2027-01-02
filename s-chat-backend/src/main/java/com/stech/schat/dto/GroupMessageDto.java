package com.stech.schat.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record GroupMessageDto(
        UUID id,
        UUID groupId,
        UUID senderId,
        String senderName,
        String senderAvatarUrl,
        String content,
        String attachmentUrl,
        Instant sentAt,
        boolean deleted,
        Instant editedAt,
        Reply replyTo,
        List<Reaction> reactions,
        List<UUID> mentions,
        int readByCount,
        int recipientCount,
        String clientMessageId
) {
    /** The message being replied to (a short preview, never the whole thing). */
    public record Reply(UUID messageId, UUID senderId, String senderName, String snippet, String attachmentUrl, boolean deleted) {}

    /** One member's reaction. Clients group these into counts and work out "reacted by me". */
    public record Reaction(UUID userId, String reactionType) {}
}
