package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "group_message_reactions")
@IdClass(GroupMessageReaction.Key.class)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class GroupMessageReaction {
    @Id @Column(name = "message_id")
    private UUID messageId;
    @Id @Column(name = "user_id")
    private UUID userId;
    @Column(name = "reaction_type", nullable = false, length = 16)
    private String reactionType;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static class Key implements Serializable {
        private UUID messageId;
        private UUID userId;

        public Key() {}

        public Key(UUID messageId, UUID userId) {
            this.messageId = messageId;
            this.userId = userId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && java.util.Objects.equals(messageId, k.messageId) && java.util.Objects.equals(userId, k.userId);
        }

        @Override
        public int hashCode() { return java.util.Objects.hash(messageId, userId); }
    }
}
