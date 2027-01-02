package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_blocked_developers")
@IdClass(UserBlockedDeveloper.Key.class)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class UserBlockedDeveloper {
    @Id @Column(name = "user_id")
    private UUID userId;
    @Id @Column(name = "developer_id")
    private UUID developerId;
    @Column(name = "app_name", nullable = false, length = 60)
    private String appName;
    @Column(name = "blocked_at", nullable = false)
    private Instant blockedAt;

    public static class Key implements Serializable {
        private UUID userId;
        private UUID developerId;

        public Key() {}

        public Key(UUID userId, UUID developerId) {
            this.userId = userId;
            this.developerId = developerId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && java.util.Objects.equals(userId, k.userId) && java.util.Objects.equals(developerId, k.developerId);
        }

        @Override
        public int hashCode() { return java.util.Objects.hash(userId, developerId); }
    }
}
