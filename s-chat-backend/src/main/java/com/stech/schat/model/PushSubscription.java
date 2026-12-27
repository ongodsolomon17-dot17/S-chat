package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "push_subscriptions")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class PushSubscription {
    @Id @GeneratedValue
    private UUID id;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String endpoint;
    @Column(nullable = false, length = 128)
    private String p256dh;
    @Column(nullable = false, length = 64)
    private String auth;
    @Column(name = "user_agent", length = 200)
    private String userAgent;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    @PrePersist
    void onCreate() { this.createdAt = Instant.now(); }
}
