package com.stech.schat.service;

import com.stech.schat.exception.RateLimitExceededException;
import com.stech.schat.model.Developer;
import com.stech.schat.model.DeveloperEmailCode;
import com.stech.schat.model.RecoveryChannel;
import com.stech.schat.repository.DeveloperEmailCodeRepository;
import com.stech.schat.repository.DeveloperRepository;
import com.stech.schat.security.TokenRevocationRegistry;
import com.stech.schat.service.recovery.RecoverySender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/** Email verification and password reset for developer accounts, using short-lived 6-digit codes sent by email. */
@Service
public class DeveloperEmailService {

    private static final Logger log = LoggerFactory.getLogger(DeveloperEmailService.class);
    private static final String BAD = "That code is incorrect or has expired. Request a new one.";
    private static final int TTL_MIN = 15, MAX_ATTEMPTS = 5, COOLDOWN_SEC = 60, MAX_PER_HOUR = 5;

    @org.springframework.beans.factory.annotation.Autowired
    private com.stech.schat.security.AuthStateCache authState;

    private final DeveloperRepository developers;
    private final DeveloperEmailCodeRepository codes;
    private final PasswordEncoder encoder;
    private final TokenRevocationRegistry revocations;
    private final TransactionTemplate tx;
    private final RecoverySender emailSender;
    private final PlatformSettingsService settings;
    private final byte[] hmacKey;
    private final SecureRandom random = new SecureRandom();

    public DeveloperEmailService(DeveloperRepository developers, DeveloperEmailCodeRepository codes, PasswordEncoder encoder,
                                 TokenRevocationRegistry revocations, PlatformTransactionManager txManager,
                                 java.util.List<RecoverySender> senders, PlatformSettingsService settings,
                                 @Value("${app.jwt.secret}") String jwtSecret,
                                 @Value("${app.dev.hmac-secret:}") String devSecret) {
        this.developers = developers; this.codes = codes; this.encoder = encoder; this.revocations = revocations;
        this.tx = new TransactionTemplate(txManager);
        this.emailSender = senders.stream().filter(s -> s.channel() == RecoveryChannel.EMAIL).findFirst().orElse(null);
        this.settings = settings;
        this.hmacKey = ("devmail:" + (devSecret == null || devSecret.isBlank() ? jwtSecret : devSecret)).getBytes(StandardCharsets.UTF_8);
        if (emailSender == null || !emailSender.isConfigured()) {
            log.warn("Email provider is not configured (RESEND_API_KEY): developer email verification can't work even if a super admin turns it on.");
        }
    }

    public boolean emailAvailable() { return emailSender != null && emailSender.isConfigured(); }

    /** Super-admin switch AND a working email provider. */
    public boolean featureOn() { return settings.isEnabled(PlatformSettingsService.DEV_EMAIL) && emailAvailable(); }

    /** Whether unverified developers are blocked from creating API keys. */
    public boolean enforced() { return featureOn(); }

    /** Never reveals whether the email has an account: callers always answer the same way. */
    public void sendVerification(String email) { issue(email, "VERIFY", false); }
    public void sendReset(String email) { issue(email, "RESET", true); }

    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public void verifyEmail(String email, String code) {
        if (!featureOn()) throw new IllegalArgumentException("Email verification isn't enabled");
        Developer d = developers.findByEmailIgnoreCase(email.trim()).orElseThrow(() -> new IllegalArgumentException(BAD));
        checkCode(d.getId(), "VERIFY", code);
        d.setEmailVerified(true);
        developers.save(d);
    }

    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public void resetPassword(String email, String code, String newPassword) {
        if (!featureOn()) throw new IllegalArgumentException("Password reset by email isn't enabled");
        Developer d = developers.findByEmailIgnoreCase(email.trim()).orElseThrow(() -> new IllegalArgumentException(BAD));
        checkCode(d.getId(), "RESET", code);
        d.setPasswordHash(encoder.encode(newPassword));
        d.setFailedLoginAttempts(0);
        d.setLockedUntil(null);
        d.setEmailVerified(true); // they just proved they own the inbox
        developers.save(d);
        codes.consumeActive(d.getId(), "RESET", Instant.now());
        d.setTokensValidAfter(Instant.now());
        developers.save(d);
        authState.invalidateDeveloper(d.getId());
        revocations.revokeUser(d.getId()); // signs out every portal session immediately
    }

    private void checkCode(java.util.UUID developerId, String kind, String code) {
        DeveloperEmailCode first = codes.findFirstByDeveloperIdAndKindOrderByCreatedAtDesc(developerId, kind)
                .orElseThrow(() -> new IllegalArgumentException(BAD));
        DeveloperEmailCode latest = codes.findByIdForUpdate(first.getId()).orElseThrow(() -> new IllegalArgumentException(BAD));
        Instant now = Instant.now();
        if (latest.getConsumedAt() != null || latest.getExpiresAt().isBefore(now) || latest.getAttempts() >= MAX_ATTEMPTS) {
            throw new IllegalArgumentException(BAD);
        }
        latest.setAttempts(latest.getAttempts() + 1);
        String expected = hmac(developerId + ":" + kind + ":" + code);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), latest.getCodeHash().getBytes(StandardCharsets.UTF_8))) {
            codes.save(latest);
            throw new IllegalArgumentException(BAD);
        }
        latest.setConsumedAt(now);
        codes.save(latest);
    }

    private void issue(String rawEmail, String kind, boolean requireVerifiedOrNot) {
        if (!featureOn()) return;
        Optional<Developer> found = developers.findByEmailIgnoreCase(rawEmail == null ? "" : rawEmail.trim());
        if (found.isEmpty()) return;
        Developer d = found.get();
        if (kind.equals("VERIFY") && d.isEmailVerified()) return;
        String code = String.format("%06d", random.nextInt(1_000_000));
        try {
            tx.executeWithoutResult(s -> {
                Instant now = Instant.now();
                codes.findFirstByDeveloperIdAndKindOrderByCreatedAtDesc(d.getId(), kind).ifPresent(last -> {
                    if (Duration.between(last.getCreatedAt(), now).getSeconds() < COOLDOWN_SEC) throw new RateLimitExceededException("Please wait a minute before requesting another code.");
                });
                if (codes.countByDeveloperIdAndKindAndCreatedAtAfter(d.getId(), kind, now.minus(Duration.ofHours(1))) >= MAX_PER_HOUR) {
                    throw new RateLimitExceededException("Too many codes requested. Try again later.");
                }
                codes.consumeActive(d.getId(), kind, now);
                codes.save(DeveloperEmailCode.builder().developerId(d.getId()).kind(kind)
                        .codeHash(hmac(d.getId() + ":" + kind + ":" + code)).expiresAt(now.plus(Duration.ofMinutes(TTL_MIN))).build());
            });
            emailSender.sendOtp(d.getEmail(), code, kind.equals("RESET") ? "dev_password_reset" : "dev_email_verify", TTL_MIN);
        } catch (RateLimitExceededException e) {
            log.info("Developer {} code request throttled", kind);
        } catch (Exception e) {
            log.error("Developer {} email failed: {}", kind, e.toString());
        }
    }

    @Scheduled(cron = "0 20 4 * * *")
    @Transactional
    public void purge() { codes.deleteExpiredBefore(Instant.now().minus(Duration.ofDays(2))); }

    private String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("Could not process the code", e); }
    }
}
