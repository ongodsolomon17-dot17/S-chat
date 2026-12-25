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
        return issueTokens(user);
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
        userRepository.save(user);
    }

    // noRollbackFor: the failed-attempt counter is saved and THEN we throw. Without this the exception
    // rolled the counter back, so accounts were never locked after repeated wrong passwords.
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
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

        return issueTokens(user);
    }

    private void registerFailedAttempt(User user) {
        int attempts = user.getFailedLoginAttempts() + 1;
        user.setFailedLoginAttempts(attempts);

        if (attempts >= MAX_FAILED_ATTEMPTS) {
            user.setLockedUntil(Instant.now().plus(LOCKOUT_MINUTES, ChronoUnit.MINUTES));
        }
        userRepository.save(user);
    }

    @Transactional(readOnly = true)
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

            return issueTokens(user);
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

    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) return;
        try {
            Claims claims = jwtService.parseAndValidate(refreshToken);
            if (!"refresh".equals(claims.get("type", String.class))) return;
            UUID userId = UUID.fromString(claims.getSubject());
            userRepository.findById(userId).ifPresent(user -> {
                user.setRefreshTokenVersion(user.getRefreshTokenVersion() + 1);
                userRepository.save(user);
            });
        } catch (JwtException | IllegalArgumentException ignored) {
            // Always clear the browser cookie even if the presented token is already invalid.
        }
    }

    private AuthResponse issueTokens(User user) {
        String accessToken = jwtService.generateAccessToken(user.getId(), user.getUsername(), user.getRole().name());
        String refreshToken = jwtService.generateRefreshToken(user.getId(), user.getRefreshTokenVersion());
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
