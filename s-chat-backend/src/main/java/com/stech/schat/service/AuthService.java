package com.stech.schat.service;

import com.stech.schat.dto.AuthResponse;
import com.stech.schat.dto.LoginRequest;
import com.stech.schat.dto.SignupRequest;
import com.stech.schat.exception.AccountLockedException;
import com.stech.schat.exception.DuplicateUserException;
import com.stech.schat.exception.InvalidCredentialsException;
import com.stech.schat.model.Role;
import com.stech.schat.model.User;
import com.stech.schat.repository.UserRepository;
import com.stech.schat.security.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final int LOCKOUT_MINUTES = 15;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final UserService userService;
    private final LegalService legalService;
    private final String dummyHash;

    // Names that would collide with routes or impersonate the platform.
    private static final java.util.Set<String> RESERVED_USERNAMES = java.util.Set.of(
            "admin", "administrator", "root", "support", "help", "system", "staff", "moderator", "mod",
            "api", "chat", "login", "logout", "signup", "register", "settings", "terms", "privacy",
            "about", "contact", "calls", "status", "groups", "u", "me", "null", "undefined", "s-chat", "schat",
            "stech", "stechai", "stech_ai", "stech.ai", "s_tech", "s.tech", "s_tech_ai", "ai", "assistant", "bot",
            "schat.verify", "verify", "otp", "security", "developer", "developers", "dev");

    // Field-injected so this class's constructor stays unchanged.
    @org.springframework.beans.factory.annotation.Autowired
    private SessionService sessions;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TwoFactorService twoFactor;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder,
                        JwtService jwtService, UserService userService, LegalService legalService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.userService = userService;
        this.legalService = legalService;
        // Real bcrypt hash of a random value; only used to equalise timing for unknown usernames.
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public AuthResponse signup(SignupRequest request) {
        legalService.requireCurrentTerms(request.termsVersion());
        if (RESERVED_USERNAMES.contains(request.username().toLowerCase())) {
            throw new DuplicateUserException("That username is not available");
        }
        if (userRepository.existsByUsernameIgnoreCase(request.username())) {
            throw new DuplicateUserException("That username is already taken");
        }
        if (userRepository.existsByEmailIgnoreCase(request.email())) {
            throw new DuplicateUserException("An account with that email already exists");
        }

        User user = User.builder()
                .username(request.username())
                .email(request.email().toLowerCase())
                .phoneNumber(request.phoneNumber())
                .publicId(userService.generateUniquePublicId())
                .passwordHash(passwordEncoder.encode(request.password()))
                .role(Role.USER)
                .build();

        userRepository.save(user);
        legalService.recordAcceptance(user);
        return startSessionTokens(user);
    }

    /** Changes the password and revokes every refresh session (the user must sign in again). */
    @Transactional
    public void changePassword(java.util.UUID userId, String currentPassword, String newPassword) {
        User user = userRepository.findById(userId)
                .filter(u -> !u.isDeleted())
                .orElseThrow(() -> new com.stech.schat.exception.ResourceNotFoundException("User not found"));
        if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("Your current password is incorrect");
        }
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("Choose a password you are not already using");
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setRefreshTokenVersion(user.getRefreshTokenVersion() + 1);
        sessions.revokeAll(user.getId(), "password_changed");
        userRepository.save(user);
    }

    // noRollbackFor: the failed-attempt counter is saved and THEN we throw. Without this the exception
    // rolled the counter back, so accounts were never locked after repeated wrong passwords.
    @Transactional(noRollbackFor = {InvalidCredentialsException.class, com.stech.schat.exception.TwoFactorRequiredException.class})
    public AuthResponse login(LoginRequest request) {
        User user = userRepository
                .findByUsernameIgnoreCaseOrEmailIgnoreCase(request.usernameOrEmail(), request.usernameOrEmail())
                .orElse(null);
        if (user == null) {
            // Spend the same bcrypt time as a real attempt so response time doesn't reveal which usernames exist.
            passwordEncoder.matches(request.password(), dummyHash);
            throw new InvalidCredentialsException("Incorrect username/email or password");
        }

        if (user.isDeleted()) {
            throw new InvalidCredentialsException("Incorrect username/email or password");
        }

        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now())) {
            throw new InvalidCredentialsException("Incorrect username/email or password");
        }

        if (!user.isAccountEnabled()) {
            throw new InvalidCredentialsException("Incorrect username/email or password");
        }

        boolean passwordMatches;
        try {
            passwordMatches = passwordEncoder.matches(request.password(), user.getPasswordHash());
        } catch (IllegalArgumentException ex) {
            // A legacy/corrupt password_hash must never turn a normal login attempt into HTTP 500.
            // Treat it exactly like a bad password and record the failed attempt.
            log.warn("Invalid password hash encountered for username='{}'; rejecting login", user.getUsername());
            passwordMatches = false;
        }

        if (!passwordMatches) {
            registerFailedAttempt(user);
            throw new InvalidCredentialsException("Incorrect username/email or password");
        }

        // Success: reset the failure counter and record the login
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setLastLoginAt(Instant.now());
        userRepository.save(user);

        // Password was right. If the user turned on the authenticator app (and the feature is on), one more step is needed.
        if (twoFactor != null && twoFactor.required(user.getId())) {
            throw new com.stech.schat.exception.TwoFactorRequiredException(
                    jwtService.generateTwoFactorChallenge(user.getId(), 300));
        }

        return startSessionTokens(user);
    }

    /** Step 2 of sign-in: the challenge from step 1 plus an authenticator (or backup) code. */
    @Transactional(noRollbackFor = {InvalidCredentialsException.class, IllegalArgumentException.class})
    public AuthResponse completeTwoFactorLogin(String challengeToken, String code) {
        UUID userId;
        try {
            Claims c = jwtService.parseAndValidate(challengeToken);
            if (!"2fa".equals(c.get("type", String.class))) throw new InvalidCredentialsException("Your sign-in expired. Enter your password again.");
            userId = UUID.fromString(c.getSubject());
        } catch (JwtException | IllegalArgumentException e) {
            throw new InvalidCredentialsException("Your sign-in expired. Enter your password again.");
        }
        User user = userRepository.findById(userId).orElseThrow(() -> new InvalidCredentialsException("Your sign-in expired. Enter your password again."));
        if (user.isDeleted() || !user.isAccountEnabled()) throw new InvalidCredentialsException("Incorrect username/email or password");
        twoFactor.verifyLogin(userId, code); // throws IllegalArgumentException("That code is incorrect.") on failure
        user.setLastLoginAt(Instant.now());
        userRepository.save(user);
        return startSessionTokens(user);
    }

    private void registerFailedAttempt(User user) {
        int attempts = user.getFailedLoginAttempts() + 1;
        user.setFailedLoginAttempts(attempts);

        if (attempts >= MAX_FAILED_ATTEMPTS) {
            user.setLockedUntil(Instant.now().plus(LOCKOUT_MINUTES, ChronoUnit.MINUTES));
        }
        userRepository.save(user);
    }

    // Not read-only any more: every refresh rotates the token, and a reused token revokes its session.
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public AuthResponse refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new InvalidCredentialsException("Invalid refresh token");
        }

        try {
            Claims claims = jwtService.parseAndValidate(refreshToken);
            if (!"refresh".equals(claims.get("type", String.class))) {
                throw new InvalidCredentialsException("Invalid refresh token");
            }

            Long tokenVersion = claims.get("ver", Long.class);
            if (tokenVersion == null) throw new InvalidCredentialsException("Invalid refresh token");

            java.util.UUID userId = java.util.UUID.fromString(claims.getSubject());
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new InvalidCredentialsException("Invalid refresh token"));

            if (user.isDeleted() || !user.isAccountEnabled() || tokenVersion.longValue() != user.getRefreshTokenVersion()) {
                throw new InvalidCredentialsException("Invalid refresh token");
            }

            String sid = claims.get("sid", String.class);
            SessionService.Rotation rotation = sid == null
                    ? sessions.start(user.getId())   // token from before per-device sessions existed: adopt it once
                    : sessions.rotate(user.getId(), java.util.UUID.fromString(sid), claims.getId());
            return issueTokens(user, rotation.sessionId(), rotation.newJti());
        } catch (JwtException | IllegalArgumentException ex) {
            throw new InvalidCredentialsException("Invalid refresh token");
        }
    }

    public String issueWebSocketTicket(UUID userId) {
        User user = userRepository.findById(userId)
                .filter(u -> !u.isDeleted() && u.isAccountEnabled())
                .orElseThrow(() -> new InvalidCredentialsException("Invalid session"));
        return jwtService.generateWebSocketTicket(user.getId());
    }

    /** Signs out THIS device only; other devices stay signed in. */
    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) return;
        try {
            Claims claims = jwtService.parseAndValidate(refreshToken);
            if (!"refresh".equals(claims.get("type", String.class))) return;
            UUID userId = UUID.fromString(claims.getSubject());
            String sid = claims.get("sid", String.class);
            if (sid != null) {
                sessions.revoke(userId, UUID.fromString(sid), "logout");
            } else {
                // Pre-upgrade token without a session: fall back to the old "sign out everywhere".
                userRepository.findById(userId).ifPresent(user -> {
                    user.setRefreshTokenVersion(user.getRefreshTokenVersion() + 1);
                    userRepository.save(user);
                });
            }
        } catch (JwtException | IllegalArgumentException ignored) {
            // Always clear the browser cookie even if the presented token is already invalid.
        }
    }

    private AuthResponse startSessionTokens(User user) {
        SessionService.Rotation r = sessions.start(user.getId());
        return issueTokens(user, r.sessionId(), r.newJti());
    }

    /** newJti == null: a second tab refreshed within the grace window, so no new refresh token is issued. */
    private AuthResponse issueTokens(User user, UUID sessionId, String newJti) {
        String accessToken = jwtService.generateAccessToken(user.getId(), user.getUsername(), user.getRole().name(), sessionId);
        String refreshToken = newJti == null ? null
                : jwtService.generateRefreshToken(user.getId(), user.getRefreshTokenVersion(), sessionId, newJti);
        return new AuthResponse(
                accessToken,
                refreshToken,
                user.getUsername(),
                user.getRole().name(),
                user.getPublicId(),
                jwtService.getAccessTokenTtlSeconds()
        );
    }
}
