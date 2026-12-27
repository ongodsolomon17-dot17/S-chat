package com.stech.schat.service;

import com.stech.schat.model.User;
import com.stech.schat.model.UserTotp;
import com.stech.schat.repository.UserRepository;
import com.stech.schat.repository.UserTotpRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Authenticator-app (TOTP) two-step verification. Only active while the super admin has the feature switched on. */
@Service
public class TwoFactorService {

    public record Setup(String secret, String otpauthUri) {}
    public record Status(boolean featureEnabled, boolean enabled, int backupCodesLeft) {}

    private static final String BAD = "That code is incorrect.";
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"; // no look-alikes (0/O, 1/I/L)
    private static final int MAX_FAILS = 5, BACKUP_CODES = 10;

    private final UserTotpRepository repo;
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final PlatformSettingsService settings;
    private final SecretBox box;
    private final SecureRandom random = new SecureRandom();

    public TwoFactorService(UserTotpRepository repo, UserRepository users, PasswordEncoder encoder, PlatformSettingsService settings,
                            @Value("${app.jwt.secret}") String jwtSecret, @Value("${app.auth.totp-key:}") String totpKey) {
        this.repo = repo; this.users = users; this.encoder = encoder; this.settings = settings;
        this.box = new SecretBox(totpKey == null || totpKey.isBlank() ? jwtSecret : totpKey);
    }

    public boolean featureOn() { return settings.isEnabled(PlatformSettingsService.AUTH_APP); }

    /** Does this sign-in need a second step? */
    public boolean required(UUID userId) {
        return featureOn() && repo.findById(userId).map(UserTotp::isEnabled).orElse(false);
    }

    @Transactional(readOnly = true)
    public Status status(UUID userId) {
        Optional<UserTotp> t = repo.findById(userId);
        boolean on = t.map(UserTotp::isEnabled).orElse(false);
        return new Status(featureOn(), on, on ? backupList(t.get()).size() : 0);
    }

    @Transactional
    public Setup beginSetup(UUID userId) {
        requireFeature();
        UserTotp existing = repo.findById(userId).orElse(null);
        if (existing != null && existing.isEnabled()) throw new IllegalArgumentException("The authenticator app is already turned on");
        User u = users.findById(userId).orElseThrow();
        String secret = TotpUtil.generateSecret();
        UserTotp t = existing != null ? existing : UserTotp.builder().userId(userId).build();
        t.setSecretEnc(box.encrypt(secret));
        t.setEnabled(false);
        t.setBackupHashes("");
        t.setFailedAttempts(0);
        t.setLockedUntil(null);
        repo.save(t);
        return new Setup(secret, TotpUtil.otpauthUri("S-Chat", u.getUsername(), secret));
    }

    /** Returns the backup codes. They are shown once and only their hashes are kept. */
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public List<String> confirmSetup(UUID userId, String code) {
        requireFeature();
        UserTotp t = repo.findByIdForUpdate(userId).orElseThrow(() -> new IllegalArgumentException("Start the setup first"));
        if (t.isEnabled()) throw new IllegalArgumentException("The authenticator app is already turned on");
        checkLocked(t);
        long step = TotpUtil.verify(box.decrypt(t.getSecretEnc()), clean(code), Instant.now().getEpochSecond(), 1);
        if (step < 0) { fail(t); throw new IllegalArgumentException(BAD); }
        List<String> plain = new ArrayList<>(), hashes = new ArrayList<>();
        for (int i = 0; i < BACKUP_CODES; i++) {
            String c = randomCode();
            plain.add(c.substring(0, 5) + "-" + c.substring(5));
            hashes.add(sha(c));
        }
        t.setEnabled(true); t.setLastStep(step); t.setConfirmedAt(Instant.now());
        t.setBackupHashes(String.join(",", hashes)); t.setFailedAttempts(0); t.setLockedUntil(null);
        repo.save(t);
        return plain;
    }

    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public void disable(UUID userId, String password, String code) {
        User u = users.findById(userId).orElseThrow();
        if (!encoder.matches(password == null ? "" : password, u.getPasswordHash())) throw new IllegalArgumentException("Incorrect password");
        UserTotp t = repo.findByIdForUpdate(userId).orElseThrow(() -> new IllegalArgumentException("The authenticator app isn't turned on"));
        if (!consumeSecondFactor(t, code)) throw new IllegalArgumentException(BAD);
        repo.delete(t);
    }

    /** Second step of sign-in. Accepts an authenticator code or a one-time backup code. */
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public void verifyLogin(UUID userId, String code) {
        UserTotp t = repo.findByIdForUpdate(userId).orElseThrow(() -> new IllegalArgumentException(BAD));
        if (!consumeSecondFactor(t, code)) throw new IllegalArgumentException(BAD);
    }

    // ---- internals ----
    private boolean consumeSecondFactor(UserTotp t, String raw) {
        checkLocked(t);
        String code = clean(raw);
        boolean ok = false;
        if (code.matches("\\d{6}")) {
            long step = TotpUtil.verify(box.decrypt(t.getSecretEnc()), code, Instant.now().getEpochSecond(), 1);
            if (step > t.getLastStep()) { t.setLastStep(step); ok = true; } // a code can't be used twice
        } else if (code.length() == 10) {
            String h = sha(code);
            List<String> left = backupList(t);
            if (left.remove(h)) { t.setBackupHashes(String.join(",", left)); ok = true; }
        }
        if (ok) { t.setFailedAttempts(0); t.setLockedUntil(null); repo.save(t); return true; }
        fail(t);
        return false;
    }

    private void fail(UserTotp t) {
        t.setFailedAttempts(t.getFailedAttempts() + 1);
        if (t.getFailedAttempts() >= MAX_FAILS) { t.setLockedUntil(Instant.now().plus(Duration.ofMinutes(15))); t.setFailedAttempts(0); }
        repo.save(t);
    }

    private void checkLocked(UserTotp t) {
        if (t.getLockedUntil() != null && t.getLockedUntil().isAfter(Instant.now())) {
            throw new IllegalArgumentException("Too many incorrect codes. Try again in 15 minutes.");
        }
    }

    private void requireFeature() {
        if (!featureOn()) throw new IllegalArgumentException("The authenticator app isn't available right now");
    }

    private static String clean(String s) { return s == null ? "" : s.replace(" ", "").replace("-", "").toUpperCase(); }

    private List<String> backupList(UserTotp t) {
        return t.getBackupHashes().isBlank() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(t.getBackupHashes().split(",")));
    }

    private String randomCode() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    private static String sha(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
