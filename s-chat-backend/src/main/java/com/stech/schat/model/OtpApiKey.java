package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

/** Only the SHA-256 of the key is stored; the full secret is shown to the developer exactly once. */
@Entity
@Table(name = "otp_api_keys")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class OtpApiKey {
    @Id @GeneratedValue
    private UUID id;
    @Column(name = "developer_id", nullable = false)
    private UUID developerId;
    @Column(name = "app_name", nullable = false, length = 60)
    private String appName;
    @Column(name = "key_prefix", nullable = false, length = 24)
    private String keyPrefix;
    @Column(name = "key_hash", nullable = false, length = 64)
    private String keyHash;
    @Column(name = "daily_limit", nullable = false)
    private int dailyLimit;
    // Test keys never message a real person; see DmOtpService.sandboxSend.
    @Column(nullable = false)
    @Builder.Default
    private boolean sandbox = false;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "last_used_at")
    private Instant lastUsedAt;
    @Column(name = "revoked_at")
    private Instant revokedAt;

    @PrePersist
    void onCreate() { this.createdAt = Instant.now(); }
}
