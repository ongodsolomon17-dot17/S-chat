package com.stech.schat.service;

import com.stech.schat.exception.InvalidCredentialsException;
import com.stech.schat.model.Developer;
import com.stech.schat.model.OtpApiKey;
import com.stech.schat.repository.DeveloperRepository;
import com.stech.schat.repository.DmOtpRequestRepository;
import com.stech.schat.repository.OtpApiKeyRepository;
import com.stech.schat.security.JwtService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

/** Developer accounts for the OTP platform: sign-up, sign-in and API-key management. */
@Service
public class DeveloperService {

    public record KeyView(UUID id, String appName, String prefix, Instant createdAt, Instant lastUsedAt,
                          Instant revokedAt, int dailyLimit, long sent24h, long verified24h, long sent30d, boolean sandbox) {}
    public record CreatedKey(String key, KeyView view) {}
    public record Session(String token, long expiresInSeconds, Map<String, Object> developer) {}

    private static final Pattern APP_NAME = Pattern.compile("^[\\p{L}\\p{N} ._&'-]{2,40}$");
    // App names appear inside the DM users receive, so they must not impersonate the platform itself.
    private static final List<String> RESERVED = List.of("s-chat", "schat", "s chat", "stech", "s-tech", "verify", "security");
    private static final int MAX_FAILED = 5;

    private final DeveloperRepository developers;
    private final OtpApiKeyRepository keys;
    private final DmOtpRequestRepository requests;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    @org.springframework.beans.factory.annotation.Autowired
    private DeveloperEmailService emailService;

    private final String dummyHash;
    private final long tokenTtlMinutes;
    private final int maxKeys, defaultDailyLimit;
    private final SecureRandom random = new SecureRandom();

    public DeveloperService(DeveloperRepository developers, OtpApiKeyRepository keys, DmOtpRequestRepository requests,
                            PasswordEncoder encoder, JwtService jwt,
                            @Value("${app.dev.token-ttl-minutes:120}") long tokenTtlMinutes,
                            @Value("${app.dev.max-keys-per-developer:5}") int maxKeys,
                            @Value("${app.dev.default-daily-limit:100}") int defaultDailyLimit) {
        this.developers = developers;
        this.keys = keys;
        this.requests = requests;
        this.encoder = encoder;
        this.jwt = jwt;
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
        this.tokenTtlMinutes = tokenTtlMinutes;
        this.maxKeys = maxKeys;
        this.defaultDailyLimit = defaultDailyLimit;
    }

    @Transactional
    public Session signup(String email, String password, String name) {
        String e = email.trim().toLowerCase();
        if (developers.existsByEmailIgnoreCase(e)) throw new IllegalArgumentException("A developer account with that email already exists");
        Developer d = developers.save(Developer.builder().email(e).passwordHash(encoder.encode(password)).displayName(name.trim()).build());
        final String signedUpEmail = d.getEmail();
        if (emailService != null) org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() { emailService.sendVerification(signedUpEmail); }
                });
        return session(d);
    }

    // noRollbackFor: the failed-attempt counter must be saved even though we throw.
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public Session login(String email, String password) {
        Developer d = developers.findByEmailIgnoreCase(email.trim()).orElse(null);
        if (d == null) {
            encoder.matches(password, dummyHash); // equalise timing for unknown emails
            throw new InvalidCredentialsException("Incorrect email or password");
        }
        boolean locked = d.getLockedUntil() != null && d.getLockedUntil().isAfter(Instant.now());
        boolean ok = encoder.matches(password, d.getPasswordHash());
        if (ok && !locked && !d.isEnabled()) {
            throw new InvalidCredentialsException("This developer account is suspended" + (d.getSuspendedReason() == null ? "." : ": " + d.getSuspendedReason()));
        }
        if (locked || !d.isEnabled() || !ok) {
            if (!ok && !locked) {
                d.setFailedLoginAttempts(d.getFailedLoginAttempts() + 1);
                if (d.getFailedLoginAttempts() >= MAX_FAILED) d.setLockedUntil(Instant.now().plus(15, ChronoUnit.MINUTES));
                developers.save(d);
            }
            throw new InvalidCredentialsException("Incorrect email or password");
        }
        d.setFailedLoginAttempts(0);
        d.setLockedUntil(null);
        d.setLastLoginAt(Instant.now());
        developers.save(d);
        return session(d);
    }

    public Map<String, Object> me(UUID developerId) {
        Developer d = developers.findById(developerId).filter(Developer::isEnabled)
                .orElseThrow(() -> new InvalidCredentialsException("Session expired"));
        return profile(d);
    }

    @Transactional(readOnly = true)
    public List<KeyView> listKeys(UUID developerId) {
        return keys.findByDeveloperIdOrderByCreatedAtDesc(developerId).stream().map(this::view).toList();
    }

    @Transactional
    public CreatedKey createKey(UUID developerId, String appName) { return createKey(developerId, appName, false); }

    @Transactional
    public CreatedKey createKey(UUID developerId, String appName, boolean sandbox) {
        Developer owner = developers.findById(developerId).orElseThrow(() -> new InvalidCredentialsException("Session expired"));
        if (!sandbox && emailService != null && emailService.enforced() && !owner.isEmailVerified()) { // test keys never reach real people, so they're allowed before verification
            throw new IllegalArgumentException("Verify your email address first. We sent you a 6-digit code.");
        }
        String name = appName == null ? "" : appName.trim();
        if (!APP_NAME.matcher(name).matches()) throw new IllegalArgumentException("App name must be 2-40 characters (letters, numbers, spaces, . _ & ' -)");
        String lower = name.toLowerCase();
        if (RESERVED.stream().anyMatch(lower::contains)) throw new IllegalArgumentException("That app name isn't allowed");
        if (keys.countByDeveloperIdAndRevokedAtIsNull(developerId) >= maxKeys) {
            throw new IllegalArgumentException("You can have up to " + maxKeys + " active keys. Revoke one first.");
        }
        byte[] raw = new byte[24];
        random.nextBytes(raw);
        String secret = (sandbox ? "schat_sk_test_" : "schat_sk_") + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        OtpApiKey k = keys.save(OtpApiKey.builder().developerId(developerId).appName(name)
                .keyPrefix(secret.substring(0, sandbox ? 18 : 13)).keyHash(sha256Hex(secret)).dailyLimit(sandbox ? 1000 : defaultDailyLimit).sandbox(sandbox).build());
        return new CreatedKey(secret, view(k));
    }

    @Transactional
    public void revokeKey(UUID developerId, UUID keyId) {
        OtpApiKey k = keys.findByIdAndDeveloperId(keyId, developerId).orElseThrow(() -> new IllegalArgumentException("Key not found"));
        if (k.getRevokedAt() == null) { k.setRevokedAt(Instant.now()); keys.save(k); }
    }

    /** Resolves "Authorization: Bearer schat_sk_..." to an active key of an enabled developer. */
    @Transactional
    public Optional<OtpApiKey> authenticateKey(String header) {
        if (header == null || !header.startsWith("Bearer ")) return Optional.empty();
        String k = header.substring(7).trim();
        if (!k.startsWith("schat_sk_") || k.length() > 128) return Optional.empty();
        Optional<OtpApiKey> found = keys.findByKeyHash(sha256Hex(k)).filter(x -> x.getRevokedAt() == null)
                .filter(x -> developers.findById(x.getDeveloperId()).map(Developer::isEnabled).orElse(false));
        found.ifPresent(x -> {
            if (x.getLastUsedAt() == null || x.getLastUsedAt().isBefore(Instant.now().minusSeconds(60))) {
                x.setLastUsedAt(Instant.now());
                keys.save(x);
            }
        });
        return found;
    }

    private KeyView view(OtpApiKey k) {
        Instant now = Instant.now();
        return new KeyView(k.getId(), k.getAppName(), k.getKeyPrefix(), k.getCreatedAt(), k.getLastUsedAt(), k.getRevokedAt(),
                k.getDailyLimit(),
                requests.countByApiKeyIdAndCreatedAtAfter(k.getId(), now.minus(Duration.ofHours(24))),
                requests.countByApiKeyIdAndVerifiedAtAfter(k.getId(), now.minus(Duration.ofHours(24))),
                requests.countByApiKeyIdAndCreatedAtAfter(k.getId(), now.minus(Duration.ofDays(30))), k.isSandbox());
    }

    private Session session(Developer d) {
        long ttl = tokenTtlMinutes * 60;
        return new Session(jwt.generateDeveloperToken(d.getId(), ttl), ttl, profile(d));
    }

    private static Map<String, Object> profile(Developer d) {
        return Map.of("id", d.getId().toString(), "email", d.getEmail(), "name", d.getDisplayName(), "emailVerified", d.isEmailVerified());
    }

    static String sha256Hex(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
