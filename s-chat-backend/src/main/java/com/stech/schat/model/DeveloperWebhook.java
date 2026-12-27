package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "developer_webhooks")
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class DeveloperWebhook {
    @Id @GeneratedValue
    private UUID id;
    @Column(name = "developer_id", nullable = false)
    private UUID developerId;
    @Column(nullable = false, length = 2048)
    private String url;
    @Column(name = "secret_enc", nullable = false, columnDefinition = "TEXT")
    private String secretEnc;
    @Column(nullable = false)
    @Builder.Default
    private boolean enabled = true;
    @Column(name = "failure_count", nullable = false)
    private int failureCount;
    @Column(name = "last_status")
    private Integer lastStatus;
    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;
    @Column(name = "disabled_reason", length = 120)
    private String disabledReason;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() { this.createdAt = Instant.now(); }
}
