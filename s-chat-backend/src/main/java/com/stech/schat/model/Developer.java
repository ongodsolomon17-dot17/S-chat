package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "developers")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class Developer {
    @Id @GeneratedValue
    private UUID id;
    @Column(nullable = false, length = 255)
    private String email;
    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;
    @Column(name = "display_name", nullable = false, length = 80)
    private String displayName;
    @Column(nullable = false)
    @Builder.Default
    private boolean enabled = true;
    @Column(name = "tokens_valid_after")
    private Instant tokensValidAfter;
    @Column(name = "suspended_at")
    private Instant suspendedAt;
    @Column(name = "suspended_reason", length = 200)
    private String suspendedReason;
    @Column(name = "email_verified", nullable = false)
    private boolean emailVerified;
    @Column(name = "failed_login_attempts", nullable = false)
    private int failedLoginAttempts;
    @Column(name = "locked_until")
    private Instant lockedUntil;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @PrePersist
    void onCreate() { this.createdAt = Instant.now(); }
}
