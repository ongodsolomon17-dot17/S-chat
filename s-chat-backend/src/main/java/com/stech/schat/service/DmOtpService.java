package com.stech.schat.service;

import com.stech.schat.dto.ChatMessageDto;
import com.stech.schat.model.*;
import com.stech.schat.repository.*;
import com.stech.schat.websocket.WebSocketSessionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
 * S-Chat as an OTP provider. A developer's server asks us to verify an S-Chat user (by username or S-Chat ID); we DM a
 * 6-digit code from the official "S-Chat Verify" account; the developer's server later asks us whether the code the
 * person typed is right. Codes are stored only as keyed hashes and are wiped from the chat history once used or expired.
 */
@Service
public class DmOtpService {

    public static class DmOtpException extends RuntimeException {
        public final int status;
        public final String code;
        public DmOtpException(int status, String code, String message) { super(message); this.status = status; this.code = code; }
    }
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record SendResult(UUID requestId, int expiresInSeconds, String hint) {}
    public record VerifyResult(boolean valid, String reason, Integer attemptsLeft, String sub, String username, String purpose) {}

    private static final Logger log = LoggerFactory.getLogger(DmOtpService.class);
    private static final Pattern IDENT = Pattern.compile("^[A-Za-z0-9_.\\-]{1,64}$");
    private static final Pattern PURPOSE = Pattern.compile("^[a-z][a-z0-9_]{2,31}$");
    private static final String SCRUBBED = "🔐 This verification code is no longer valid.";

    @org.springframework.beans.factory.annotation.Autowired
    private com.stech.schat.repository.UserBlockedDeveloperRepository blockedDevelopers;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WebhookService webhooks;

    private final DmOtpRequestRepository requests;
    private final UserRepository users;
    private final FriendRequestRepository friendships;
    private final FriendService friendService;
    private final ChatService chatService;
    private final ChatMessageRepository messages;
    private final WebSocketSessionRegistry sessions;
    private final SystemSender systemSender;
    private final byte[] hmacKey;
    private final int ttlMinutes, maxAttempts, perUserPerHour, keyUserCooldownSeconds;
    private final SecureRandom random = new SecureRandom();

    public DmOtpService(DmOtpRequestRepository requests, UserRepository users, FriendRequestRepository friendships,
                        FriendService friendService, ChatService chatService, ChatMessageRepository messages,
                        WebSocketSessionRegistry sessions, SystemSender systemSender,
                        @Value("${app.jwt.secret}") String jwtSecret,
                        @Value("${app.dev.hmac-secret:}") String devSecret,
                        @Value("${app.dev.otp-ttl-minutes:5}") int ttlMinutes,
                        @Value("${app.dev.otp-max-attempts:5}") int maxAttempts,
                        @Value("${app.dev.otp-per-user-per-hour:5}") int perUserPerHour,
                        @Value("${app.dev.otp-key-user-cooldown-seconds:30}") int cooldown) {
        this.requests = requests; this.users = users; this.friendships = friendships; this.friendService = friendService;
        this.chatService = chatService; this.messages = messages; this.sessions = sessions; this.systemSender = systemSender;
        this.hmacKey = ("dmotp:" + (devSecret == null || devSecret.isBlank() ? jwtSecret : devSecret)).getBytes(StandardCharsets.UTF_8);
        this.ttlMinutes = Math.max(1, ttlMinutes); this.maxAttempts = Math.max(1, maxAttempts);
        this.perUserPerHour = Math.max(1, perUserPerHour); this.keyUserCooldownSeconds = Math.max(0, cooldown);
    }

    public SendResult send(OtpApiKey key, String identifier, String rawPurpose) {
        UUID sys = systemSender.ensure();
        if (sys == null) throw new DmOtpException(503, "delivery_unavailable", "Code delivery is temporarily unavailable.");
        String ident = identifier == null ? "" : identifier.trim();
        if (ident.startsWith("@")) ident = ident.substring(1);
        if (!IDENT.matcher(ident).matches()) throw new DmOtpException(400, "invalid_user", "Provide the person's S-Chat username or S-Chat ID.");
        String purpose = rawPurpose == null || rawPurpose.isBlank() ? "login" : rawPurpose.trim().toLowerCase();
        if (!PURPOSE.matcher(purpose).matches()) throw new DmOtpException(400, "invalid_purpose", "Purpose must be 3-32 lowercase letters, digits or underscores.");

        if (key.isSandbox()) return sandboxSend(key, ident, purpose);

        final String lookup = ident;
        User user = users.findByUsernameIgnoreCase(lookup).or(() -> users.findByPublicId(lookup))
                .filter(u -> !u.isDeleted() && u.isAccountEnabled() && !u.getId().equals(sys))
                .orElseThrow(() -> new DmOtpException(404, "user_not_found", "No S-Chat account matches that username or ID."));
        if (!user.isOtpDmEnabled() || blockedDevelopers.existsByUserIdAndDeveloperId(user.getId(), key.getDeveloperId())) {
            throw new DmOtpException(403, "user_unavailable", "This person can't receive verification codes."); // deliberately the same answer as a block
        }
        if (friendService.isBlockedEitherWay(sys, user.getId())) {
            throw new DmOtpException(403, "user_unavailable", "This person can't receive verification codes.");
        }

        Instant now = Instant.now();
        if (requests.countByApiKeyIdAndCreatedAtAfter(key.getId(), now.minus(Duration.ofHours(24))) >= key.getDailyLimit()) {
            throw new DmOtpException(429, "daily_limit_reached", "This API key reached its daily limit.");
        }
        if (requests.countByUserIdAndCreatedAtAfter(user.getId(), now.minus(Duration.ofHours(1))) >= perUserPerHour) {
            throw new DmOtpException(429, "user_rate_limited", "Too many codes were sent to this person recently. Try again later.");
        }
        requests.findFirstByApiKeyIdAndUserIdOrderByCreatedAtDesc(key.getId(), user.getId()).ifPresent(last -> {
            long wait = keyUserCooldownSeconds - Duration.between(last.getCreatedAt(), now).getSeconds();
            if (wait > 0) throw new DmOtpException(429, "cooldown", "Wait " + wait + " seconds before sending another code to this person.");
        });

        ensureDmChannel(sys, user.getId());
        String code = String.format("%06d", random.nextInt(1_000_000));
        DmOtpRequest req = requests.save(DmOtpRequest.builder().apiKeyId(key.getId()).developerId(key.getDeveloperId())
                .userId(user.getId()).purpose(purpose).codeHash(codeHash(user.getId(), key.getId(), purpose, code))
                .expiresAt(now.plus(Duration.ofMinutes(ttlMinutes))).build());
        try {
            String text = "🔐 " + key.getAppName() + " is verifying it's you.\n\nYour code: " + code + "\n\nIt expires in " + ttlMinutes
                    + " minutes. Never share this code with anyone. S-Chat will never ask you for it. Didn't request it? Ignore this message.";
            ChatMessageDto dto = chatService.sendMessage(sys, user.getId(), text, null, null, null);
            req.setMessageId(dto.id());
            requests.save(req);
            chatService.pushToOtherParticipant(dto, sys);
        } catch (RuntimeException e) {
            log.error("DM OTP delivery failed: {}", e.toString());
            requests.deleteById(req.getId());
            throw new DmOtpException(502, "delivery_failed", "We couldn't deliver the code. Try again shortly.");
        }
        emit(key, "otp.sent", req, false, null);
        return new SendResult(req.getId(), ttlMinutes * 60, null);
    }

    private static final UUID NIL_USER = new UUID(0L, 0L);
    private static final String SANDBOX_CODE = "123456";

    /**
     * Test keys never message anyone. The code is always 123456. Magic usernames let a developer exercise every error path:
     * sandbox_not_found, sandbox_blocked, sandbox_rate_limited.
     */
    private SendResult sandboxSend(OtpApiKey key, String ident, String purpose) {
        switch (ident.toLowerCase()) {
            case "sandbox_not_found" -> throw new DmOtpException(404, "user_not_found", "No S-Chat account matches that username or ID. (sandbox)");
            case "sandbox_blocked" -> throw new DmOtpException(403, "user_unavailable", "This person can't receive verification codes. (sandbox)");
            case "sandbox_rate_limited" -> throw new DmOtpException(429, "user_rate_limited", "Too many codes were sent to this person recently. (sandbox)");
            default -> { }
        }
        Instant now = Instant.now();
        if (requests.countByApiKeyIdAndCreatedAtAfter(key.getId(), now.minus(Duration.ofHours(24))) >= key.getDailyLimit()) {
            throw new DmOtpException(429, "daily_limit_reached", "This API key reached its daily limit.");
        }
        DmOtpRequest req = requests.save(DmOtpRequest.builder().apiKeyId(key.getId()).developerId(key.getDeveloperId())
                .userId(NIL_USER).testIdentifier(ident).purpose(purpose).codeHash(codeHash(NIL_USER, key.getId(), purpose, SANDBOX_CODE))
                .expiresAt(now.plus(Duration.ofMinutes(ttlMinutes))).build());
        emit(key, "otp.sent", req, true, null);
        return new SendResult(req.getId(), ttlMinutes * 60, "Sandbox key: no message was sent. Verify with the code " + SANDBOX_CODE + ".");
    }

    private void emit(OtpApiKey key, String type, DmOtpRequest r, boolean sandbox, String sub) {
        if (webhooks == null) return;
        try {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("requestId", r.getId().toString());
            d.put("purpose", r.getPurpose());
            d.put("app", key.getAppName());
            d.put("sandbox", sandbox);
            if (sub != null) d.put("sub", sub);
            webhooks.emit(key.getDeveloperId(), type, d);
        } catch (RuntimeException e) {
            log.debug("Webhook event skipped: {}", e.toString());
        }
    }

    /** Returns 200-style results for every outcome so wrong guesses are saved (no exception rollback). */
    @Transactional
    public VerifyResult verify(OtpApiKey key, UUID requestId, String code) {
        DmOtpRequest r = requests.findByIdForUpdate(requestId).filter(x -> x.getApiKeyId().equals(key.getId())).orElse(null);
        if (r == null) return new VerifyResult(false, "not_found", null, null, null, null);
        Instant now = Instant.now();
        if (r.getVerifiedAt() != null) return new VerifyResult(false, "already_used", null, null, null, null);
        if (r.getExpiresAt().isBefore(now)) return new VerifyResult(false, "expired", null, null, null, null);
        if (r.getAttempts() >= maxAttempts) return new VerifyResult(false, "too_many_attempts", 0, null, null, null);
        r.setAttempts(r.getAttempts() + 1);
        String expected = codeHash(r.getUserId(), r.getApiKeyId(), r.getPurpose(), code);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), r.getCodeHash().getBytes(StandardCharsets.UTF_8))) {
            requests.save(r);
            emit(key, "otp.failed", r, r.getTestIdentifier() != null, null);
            return new VerifyResult(false, "invalid_code", maxAttempts - r.getAttempts(), null, null, null);
        }
        r.setVerifiedAt(now);
        requests.save(r);
        boolean sandbox = r.getTestIdentifier() != null;
        String username = sandbox ? r.getTestIdentifier() : users.findById(r.getUserId()).map(User::getUsername).orElse(null);
        String sub = sandbox ? hmac("sub:" + key.getDeveloperId() + ":sandbox:" + r.getTestIdentifier()).substring(0, 32) : sub(key.getDeveloperId(), r.getUserId());
        emit(key, "otp.verified", r, sandbox, sub);
        return new VerifyResult(true, null, null, sub, username, r.getPurpose());
    }

    /** Wipes the code from the chat once it is used or expired, so codes don't sit in message history. */
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    @Transactional
    public void scrubFinished() {
        UUID sys = systemSender.ensure();
        if (sys == null) return;
        for (DmOtpRequest r : requests.findScrubbable(Instant.now(), PageRequest.of(0, 100))) {
            messages.findById(r.getMessageId()).ifPresent(m -> {
                m.setContent(SCRUBBED);
                messages.save(m);
                sessions.send(r.getUserId(), Map.of("type", "message_edited", "id", m.getId().toString(),
                        "conversationWith", sys.toString(), "content", SCRUBBED, "editedAt", Instant.now().toString()));
            });
            r.setScrubbedAt(Instant.now());
            requests.save(r);
        }
    }

    @Scheduled(cron = "0 15 4 * * *")
    @Transactional
    public void purgeOld() { requests.deleteCreatedBefore(Instant.now().minus(Duration.ofDays(35))); }

    /** Makes the system sender a "friend" so the DM shows up in the person's chat list; never overrides a block. */
    private void ensureDmChannel(UUID sys, UUID userId) {
        if (friendships.areFriends(sys, userId)) return;
        try {
            FriendRequest fr = friendships.findByRequesterIdAndAddresseeId(sys, userId).orElseGet(() ->
                    FriendRequest.builder().requesterId(sys).addresseeId(userId).matchedVia("SYSTEM").build());
            fr.setStatus(FriendRequestStatus.ACCEPTED);
            fr.setRespondedAt(Instant.now());
            friendships.save(fr);
        } catch (DataIntegrityViolationException race) {
            if (!friendships.areFriends(sys, userId)) throw race;
        }
    }

    /** Stable per-developer identifier: the same person gets different ids in different developers' apps. */
    private String sub(UUID developerId, UUID userId) { return hmac("sub:" + developerId + ":" + userId).substring(0, 32); }

    private String codeHash(UUID userId, UUID keyId, String purpose, String code) {
        return hmac("code:" + userId + ":" + keyId + ":" + purpose + ":" + code);
    }

    private String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException("Could not process the code", e); }
    }
}
