package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "dm_otp_requests")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class DmOtpRequest {
    @Id @GeneratedValue
    private UUID id;
    @Column(name = "api_key_id", nullable = false)
    private UUID apiKeyId;
    @Column(name = "developer_id", nullable = false)
    private UUID developerId;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(nullable = false, length = 32)
    private String purpose;
    @Column(name = "code_hash", nullable = false, length = 64)
    private String codeHash;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "test_identifier", length = 70)
    private String testIdentifier;
    @Column(name = "message_id")
    private UUID messageId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(name = "verified_at")
    private Instant verifiedAt;
    @Column(name = "scrubbed_at")
    private Instant scrubbedAt;

    @PrePersist
    void onCreate() { this.createdAt = Instant.now(); }
}
