package com.stech.schat.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "app_users", uniqueConstraints = {
        @UniqueConstraint(columnNames = "username"),
        @UniqueConstraint(columnNames = "email"),
        @UniqueConstraint(columnNames = "public_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue
    private UUID id;

    @Column(nullable = false, length = 32)
    private String username;

    @Column(nullable = false, length = 255)
    private String email;

    @Column(name = "phone_number", length = 32)
    private String phoneNumber;

    // The user-facing "S-Chat ID" used only for adding friends — separate from the
    // internal UUID primary key so it's safe to show and safe to let users edit.
    @Column(name = "public_id", nullable = false, length = 32)
    private String publicId;

    @Column(name = "profile_picture_url", length = 512)
    private String profilePictureUrl;

    // Contact (phone/email) lookup is the default; when true, only publicId adds are allowed.
    @Column(name = "add_by_id_only", nullable = false)
    @Builder.Default
    private boolean addByIdOnly = false;

    // When true, incoming friend requests need this user to accept/decline.
    // When false, requests are auto-accepted.
    @Column(name = "approval_required", nullable = false)
    @Builder.Default
    private boolean approvalRequired = true;

    // BCrypt hash only — plaintext passwords are never stored or logged
    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    @Builder.Default
    private Role role = Role.USER;

    @Column(name = "account_enabled", nullable = false)
    @Builder.Default
    private boolean accountEnabled = true;

    // Soft-delete: disables login and hides the user from search/add, but
    // existing messages and friendships that reference this id are untouched.
    @Column(name = "deleted", nullable = false)
    @Builder.Default
    private boolean deleted = false;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "failed_login_attempts", nullable = false)
    @Builder.Default
    private int failedLoginAttempts = 0;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    // Incremented whenever the refresh session is revoked (logout/account disable).
    // Refresh JWTs carry this version so a stolen refresh token cannot remain valid
    // after revocation.
    @Column(name = "refresh_token_version", nullable = false)
    @Builder.Default
    private long refreshTokenVersion = 0L;

    @Column(length = 160)
    private String bio;

    // When false, /chat/{username} is hidden from everyone who is not already a friend.
    @Column(name = "chat_link_enabled", nullable = false)
    @Builder.Default
    private boolean chatLinkEnabled = true;

    // Access tokens issued before this instant are void (set on sign-out-everywhere, password change, suspension).
    @Column(name = "tokens_valid_after")
    private java.time.Instant tokensValidAfter;

    // Master switch: when false, apps can't send this person verification codes via S-Chat.
    @Column(name = "otp_dm_enabled", nullable = false)
    @Builder.Default
    private boolean otpDmEnabled = true;

    @Column(name = "terms_version", length = 32)
    private String termsVersion;

    @Column(name = "terms_accepted_at")
    private Instant termsAcceptedAt;

    @Column(name = "privacy_version", length = 32)
    private String privacyVersion;

    @Column(name = "privacy_accepted_at")
    private Instant privacyAcceptedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }
}
