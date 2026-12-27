package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_totp")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class UserTotp {
    @Id
    @Column(name = "user_id")
    private UUID userId;
    @Column(name = "secret_enc", nullable = false, columnDefinition = "TEXT")
    private String secretEnc;
    @Column(nullable = false)
    private boolean enabled;
    @Column(name = "last_step", nullable = false)
    private long lastStep;
    @Column(name = "backup_hashes", nullable = false, columnDefinition = "TEXT")
    @Builder.Default
    private String backupHashes = "";
    @Column(name = "failed_attempts", nullable = false)
    private int failedAttempts;
    @Column(name = "locked_until")
    private Instant lockedUntil;
    @Column(name = "created_at", nullable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();
    @Column(name = "confirmed_at")
    private Instant confirmedAt;
}
