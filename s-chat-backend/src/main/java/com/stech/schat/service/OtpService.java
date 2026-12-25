package com.stech.schat.service;

import com.stech.schat.exception.RateLimitExceededException;
import com.stech.schat.model.OtpRequest;
import com.stech.schat.model.RecoveryChannel;
import com.stech.schat.repository.OtpRequestRepository;
import com.stech.schat.security.JwtService;
import com.stech.schat.service.recovery.RecoverySender;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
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
import java.util.*;
import java.util.regex.Pattern;

/**
 * Stand-alone OTP provider. Any client (the hosted OTP page, another app, S-Chat itself) can:
 *   1. send   - a 6-digit code goes to an email / SMS / WhatsApp destination
 *   2. verify - the right code returns a short-lived, single-use verification token
 *   3. introspect - the owner's backend exchanges that token (with its API key) for a yes/no and consumes it
 * Codes and destinations are stored only as keyed hashes. Codes expire, allow a few guesses, and are single-use.
 */
@Service
public class OtpService {

    private static final Logger log = LoggerFactory.getLogger(OtpService.class);
    public static final String BAD_CODE = "That code is incorrect or has expired. Request a new one.";
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,190}\\.[^@\\s.]{2,}$");
    private static final Pattern PURPOSE = Pattern.compile("^[a-z][a-z0-9_]{2,31}$");

    public record SendResult(UUID requestId, int expiresInSeconds, int resendAfterSeconds,
                             String maskedDestination, String channel, String purpose) {}
    public record VerifyResult(boolean verified, String verificationToken, int tokenExpiresInSeconds,
                               String purpose, String maskedDestination) {}
    public record Introspection(boolean active, boolean matches, String purpose, String channel, String maskedDestination) {}
    private static final Introspection INACTIVE = new Introspection(false, false, null, null, null);

    private final OtpRequestRepository repo;
    private final JwtService jwtService;
    private final TransactionTemplate tx;
    private final Map<RecoveryChannel, RecoverySender> senders = new EnumMap<>(RecoveryChannel.class);
    private final byte[] hmacKey;
    private final int ttlMinutes, maxAttempts, cooldownSeconds, maxPerHour, verificationTtlMinutes;
    private final Set<String> allowedPurposes = new HashSet<>();
    private final List<String> allowedPrefixes = new ArrayList<>();
    private final List<byte[]> apiKeyHashes = new ArrayList<>();
    private final SecureRandom random = new SecureRandom();

    public OtpService(OtpRequestRepository repo, JwtService jwtService, PlatformTransactionManager txManager,
                      List<RecoverySender> allSenders,
                      @Value("${app.jwt.secret}") String jwtSecret,
                      @Value("${app.otp.hmac-secret:}") String otpSecret,
                      @Value("${app.otp.ttl-minutes:5}") int ttlMinutes,
                      @Value("${app.otp.max-attempts:5}") int maxAttempts,
                      @Value("${app.otp.resend-cooldown-seconds:60}") int cooldownSeconds,
                      @Value("${app.otp.max-per-destination-per-hour:5}") int maxPerHour,
                      @Value("${app.otp.verification-ttl-minutes:10}") int verificationTtlMinutes,
                      @Value("${app.otp.allowed-purposes:signup,login,phone_verify,recovery,generic}") String purposes,
                      @Value("${app.otp.allowed-prefixes:}") String prefixes,
                      @Value("${app.otp.api-keys:}") String apiKeys) {
        this.repo = repo;
        this.jwtService = jwtService;
        this.tx = new TransactionTemplate(txManager);
        allSenders.forEach(s -> senders.put(s.channel(), s));
        boolean dedicated = otpSecret != null && !otpSecret.isBlank();
        this.hmacKey = ("otp:" + (dedicated ? otpSecret : jwtSecret)).getBytes(StandardCharsets.UTF_8);
        this.ttlMinutes = Math.max(1, ttlMinutes);
        this.maxAttempts = Math.max(1, maxAttempts);
        this.cooldownSeconds = Math.max(0, cooldownSeconds);
        this.maxPerHour = Math.max(1, maxPerHour);
        this.verificationTtlMinutes = Math.max(1, verificationTtlMinutes);
        for (String p : purposes.split(",")) if (PURPOSE.matcher(p.trim()).matches()) allowedPurposes.add(p.trim());
        for (String p : prefixes.split(",")) if (p.trim().startsWith("+")) allowedPrefixes.add(p.trim());
        for (String k : apiKeys.split(",")) {
            if (k.trim().length() >= 24) apiKeyHashes.add(sha256(k.trim()));
            else if (!k.isBlank()) log.warn("An OTP API key was ignored: keys must be at least 24 characters");
        }
        if (!dedicated) log.warn("OTP_HMAC_SECRET is not set; OTP hashes use a key derived from JWT_SECRET. Set a dedicated secret.");
        log.info("OTP provider: channels={}, server API {}", availableChannels(), apiKeyHashes.isEmpty() ? "disabled" : "enabled");
    }

    public List<RecoveryChannel> availableChannels() {
        return Arrays.stream(RecoveryChannel.values())
                .filter(c -> senders.containsKey(c) && senders.get(c).isConfigured()).toList();
    }

    public SendResult send(RecoveryChannel channel, String rawDestination, String rawPurpose) {
        RecoverySender sender = senders.get(channel);
        if (sender == null || !sender.isConfigured()) {
            throw new IllegalArgumentException("That delivery method isn't available right now.");
        }
        String purpose = rawPurpose == null || rawPurpose.isBlank() ? "generic" : rawPurpose.trim().toLowerCase();
        if (!allowedPurposes.contains(purpose)) throw new IllegalArgumentException("Unknown purpose");
        String destination = normalize(channel, rawDestination);
        String destHash = hmac("dest:" + destination);
        String code = String.format("%06d", random.nextInt(1_000_000));

        OtpRequest saved = tx.execute(status -> {
            Instant now = Instant.now();
            repo.findFirstByDestinationHashOrderByCreatedAtDesc(destHash).ifPresent(last -> {
                long wait = cooldownSeconds - Duration.between(last.getCreatedAt(), now).getSeconds();
                if (wait > 0) throw new RateLimitExceededException("Please wait " + wait + " seconds before requesting another code.");
            });
            if (repo.countByDestinationHashAndCreatedAtAfter(destHash, now.minus(Duration.ofHours(1))) >= maxPerHour) {
                throw new RateLimitExceededException("Too many codes requested for this destination. Try again later.");
            }
            repo.consumeActive(destHash, purpose, now); // a new code invalidates older unverified ones
            return repo.save(OtpRequest.builder()
                    .channel(channel).destinationHash(destHash).destinationMasked(mask(destination))
                    .purpose(purpose).codeHash(hmac("code:" + destHash + ":" + purpose + ":" + code))
                    .expiresAt(now.plus(Duration.ofMinutes(ttlMinutes))).build());
        });

        try { // provider call happens OUTSIDE the DB transaction so a slow provider never holds a connection
            sender.sendOtp(destination, code, purpose, ttlMinutes);
        } catch (Exception e) {
            log.error("OTP delivery via {} to {} failed: {}", channel, saved.getDestinationMasked(), e.toString());
            repo.deleteById(saved.getId());
            throw new IllegalArgumentException("We couldn't deliver the code right now. Try another method or try again shortly.");
        }
        return new SendResult(saved.getId(), ttlMinutes * 60, cooldownSeconds, saved.getDestinationMasked(),
                channel.name(), purpose);
    }

    /** Wrong guesses must be saved even though we throw, hence noRollbackFor. */
    @Transactional(noRollbackFor = IllegalArgumentException.class)
    public VerifyResult verify(UUID requestId, String code) {
        OtpRequest r = repo.findByIdForUpdate(requestId).orElseThrow(() -> new IllegalArgumentException(BAD_CODE));
        Instant now = Instant.now();
        if (r.getConsumedAt() != null || r.getVerifiedAt() != null || r.getExpiresAt().isBefore(now)
                || r.getAttempts() >= maxAttempts) {
            throw new IllegalArgumentException(BAD_CODE);
        }
        r.setAttempts(r.getAttempts() + 1);
        String expected = hmac("code:" + r.getDestinationHash() + ":" + r.getPurpose() + ":" + code);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), r.getCodeHash().getBytes(StandardCharsets.UTF_8))) {
            repo.save(r);
            throw new IllegalArgumentException(BAD_CODE);
        }
        r.setVerifiedAt(now);
        repo.save(r);
        int ttl = verificationTtlMinutes * 60;
        return new VerifyResult(true, jwtService.generateOtpToken(r.getId(), ttl), ttl, r.getPurpose(), r.getDestinationMasked());
    }

    /** Server-to-server: is this token a genuine, unused verification? Optionally bind it to a destination/purpose and consume it. */
    @Transactional
    public Introspection introspect(String token, String destination, String purpose, boolean consume) {
        UUID id;
        try {
            Claims c = jwtService.parseAndValidate(token);
            if (!"otp".equals(c.get("type", String.class))) return INACTIVE;
            id = UUID.fromString(c.getSubject());
        } catch (JwtException | IllegalArgumentException e) {
            return INACTIVE;
        }
        OtpRequest r = repo.findByIdForUpdate(id).orElse(null);
        if (r == null || r.getVerifiedAt() == null || r.getConsumedAt() != null) return INACTIVE;
        boolean purposeOk = purpose == null || purpose.isBlank() || r.getPurpose().equals(purpose.trim().toLowerCase());
        boolean destOk = true;
        if (destination != null && !destination.isBlank()) {
            try {
                destOk = MessageDigest.isEqual(hmac("dest:" + normalize(r.getChannel(), destination)).getBytes(StandardCharsets.UTF_8),
                        r.getDestinationHash().getBytes(StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                destOk = false;
            }
        }
        boolean matches = purposeOk && destOk;
        if (consume && matches) {
            r.setConsumedAt(Instant.now());
            repo.save(r);
        }
        return new Introspection(true, matches, r.getPurpose(), r.getChannel().name(), r.getDestinationMasked());
    }

    public boolean serverApiEnabled() { return !apiKeyHashes.isEmpty(); }

    public boolean isValidApiKey(String presented) {
        if (presented == null || presented.isBlank()) return false;
        byte[] h = sha256(presented.trim());
        boolean ok = false;
        for (byte[] k : apiKeyHashes) ok |= MessageDigest.isEqual(k, h);
        return ok;
    }

    @Scheduled(cron = "0 45 3 * * *")
    @Transactional
    public void purgeOld() {
        int n = repo.deleteExpiredBefore(Instant.now().minus(Duration.ofDays(2)));
        if (n > 0) log.info("Purged {} old OTP requests", n);
    }

    // ---- helpers ----
    private String normalize(RecoveryChannel channel, String raw) {
        String s = raw == null ? "" : raw.trim();
        if (channel == RecoveryChannel.EMAIL) {
            s = s.toLowerCase();
            if (s.length() > 254 || !EMAIL.matcher(s).matches()) throw new IllegalArgumentException("Enter a valid email address");
            return s;
        }
        String phone = RecoveryService.normalizePhone(s);
        if (phone == null) throw new IllegalArgumentException("Enter the phone number in international format, e.g. +14155550123");
        if (!allowedPrefixes.isEmpty() && allowedPrefixes.stream().noneMatch(phone::startsWith)) {
            throw new IllegalArgumentException("Codes can't be sent to that country yet");
        }
        return phone;
    }

    private String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Could not process the code", e);
        }
    }

    private static byte[] sha256(String s) {
        try { return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String mask(String dest) {
        int at = dest.indexOf('@');
        if (at > 1) return dest.charAt(0) + "***" + dest.substring(at);
        return dest.length() < 6 ? "***" : dest.substring(0, 4) + "***" + dest.substring(dest.length() - 2);
    }
}
