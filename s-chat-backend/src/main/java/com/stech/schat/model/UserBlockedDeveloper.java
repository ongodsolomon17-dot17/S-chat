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

    public record Key(UUID userId, UUID developerId) implements Serializable {}
}
