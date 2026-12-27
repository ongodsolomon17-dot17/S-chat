package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_sessions")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class UserSession {
    @Id @GeneratedValue
    private UUID id;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(name = "current_jti_hash", nullable = false, length = 64)
    private String currentJtiHash;
    @Column(name = "prev_jti_hash", length = 64)
    private String prevJtiHash;
    @Column(name = "rotated_at")
    private Instant rotatedAt;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "last_used_at", nullable = false)
    private Instant lastUsedAt;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(name = "device_label", nullable = false, length = 120)
    private String deviceLabel;
    @Column(name = "ip_masked", length = 64)
    private String ipMasked;
    @Column(name = "revoked_at")
    private Instant revokedAt;
    @Column(name = "revoked_reason", length = 32)
    private String revokedReason;

    @PrePersist
    void onCreate() { if (createdAt == null) createdAt = Instant.now(); }
}
