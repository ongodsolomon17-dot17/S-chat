package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "developer_email_codes")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class DeveloperEmailCode {
    @Id @GeneratedValue
    private UUID id;
    @Column(name = "developer_id", nullable = false)
    private UUID developerId;
    @Column(nullable = false, length = 8)
    private String kind;
    @Column(name = "code_hash", nullable = false, length = 64)
    private String codeHash;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(name = "consumed_at")
    private Instant consumedAt;

    @PrePersist
    void onCreate() { this.createdAt = Instant.now(); }
}
