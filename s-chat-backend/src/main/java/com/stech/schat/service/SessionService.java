package com.stech.schat.service;

import com.stech.schat.exception.InvalidCredentialsException;
import com.stech.schat.model.UserSession;
import com.stech.schat.repository.UserSessionRepository;
import com.stech.schat.security.ClientIpResolver;
import com.stech.schat.security.TokenRevocationRegistry;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Per-device sessions. Each sign-in is its own session whose refresh token ROTATES on every use. Presenting an
 * already-used token means it was copied, so that one session is revoked (the other devices are unaffected).
 */
@Service
public class SessionService {

    /** newJti == null means "grace window": return an access token but keep the cookie the browser already has. */
    public record Rotation(UUID sessionId, String newJti) {}
    public record View(UUID id, String device, String ip, Instant createdAt, Instant lastUsedAt, boolean current) {}

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);
    private static final Duration GRACE = Duration.ofSeconds(10);

    @org.springframework.beans.factory.annotation.Autowired
    private com.stech.schat.repository.UserRepository users;
    @org.springframework.beans.factory.annotation.Autowired
    private com.stech.schat.security.AuthStateCache authState;

    private final UserSessionRepository repo;
    private final TokenRevocationRegistry registry;
    private final ClientIpResolver ipResolver;
    private final Duration refreshTtl, maxLife;

    public SessionService(UserSessionRepository repo, TokenRevocationRegistry registry, ClientIpResolver ipResolver,
                          @Value("${app.jwt.refresh-ttl-days:7}") long refreshTtlDays,
                          @Value("${app.jwt.session-max-days:90}") long maxLifeDays) {
        this.repo = repo;
        this.registry = registry;
        this.ipResolver = ipResolver;
        this.refreshTtl = Duration.ofDays(Math.max(1, refreshTtlDays));
        this.maxLife = Duration.ofDays(Math.max(refreshTtlDays, maxLifeDays));
    }

    /** Called on sign-in / sign-up (and to adopt a pre-upgrade refresh token once). */
    @Transactional
    public Rotation start(UUID userId) {
        String jti = newJti();
        Instant now = Instant.now();
        String[] who = describeRequest();
        UserSession s = repo.save(UserSession.builder().userId(userId).currentJtiHash(hash(jti)).lastUsedAt(now)
                .expiresAt(now.plus(refreshTtl)).deviceLabel(who[0]).ipMasked(who[1]).build());
        return new Rotation(s.getId(), jti);
    }

    // noRollbackFor: the "session burned" write must persist even though we reject the request.
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public Rotation rotate(UUID userId, UUID sessionId, String presentedJti) {
        UserSession s = repo.findByIdForUpdate(sessionId).filter(x -> x.getUserId().equals(userId))
                .orElseThrow(() -> new InvalidCredentialsException("Invalid refresh token"));
        Instant now = Instant.now();
        SessionPolicy.Decision d = SessionPolicy.decide(s.getRevokedAt() != null, s.getExpiresAt(), s.getCreatedAt(), maxLife,
                s.getCurrentJtiHash(), s.getPrevJtiHash(), s.getRotatedAt(), hash(presentedJti == null ? "" : presentedJti), now, GRACE);
        switch (d) {
            case REVOKED -> throw new InvalidCredentialsException("Invalid refresh token");
            case EXPIRED -> {
                s.setRevokedAt(now); s.setRevokedReason("expired"); repo.save(s);
                throw new InvalidCredentialsException("Invalid refresh token");
            }
            case REUSE -> {
                s.setRevokedAt(now); s.setRevokedReason("reuse_detected"); repo.save(s);
                registry.revokeSession(sessionId);
                log.warn("Refresh-token reuse detected for user {} (session {}): session revoked", userId, sessionId);
                throw new InvalidCredentialsException("Invalid refresh token");
            }
            case GRACE -> {
                s.setLastUsedAt(now); repo.save(s);
                return new Rotation(sessionId, null);
            }
            default -> {
                String jti = newJti();
                String[] who = describeRequest();
                s.setPrevJtiHash(s.getCurrentJtiHash());
                s.setCurrentJtiHash(hash(jti));
                s.setRotatedAt(now); s.setLastUsedAt(now); s.setExpiresAt(now.plus(refreshTtl));
                if (who[1] != null) s.setIpMasked(who[1]);
                repo.save(s);
                return new Rotation(sessionId, jti);
            }
        }
    }

    @Transactional
    public void revoke(UUID userId, UUID sessionId, String reason) {
        repo.findByIdForUpdate(sessionId).filter(x -> x.getUserId().equals(userId)).ifPresent(s -> {
            if (s.getRevokedAt() == null) { s.setRevokedAt(Instant.now()); s.setRevokedReason(reason); repo.save(s); }
            registry.revokeSession(sessionId);
        });
    }

    @Transactional
    public void revokeAll(UUID userId, String reason) {
        Instant now = Instant.now();
        repo.revokeAll(userId, now, reason);
        users.markTokensInvalidBefore(userId, now); // persisted, so it survives restarts and applies on every instance
        authState.invalidateUser(userId);
        registry.revokeUser(userId);
    }

    @Transactional
    public int revokeOthers(UUID userId, UUID keepSessionId, String reason) {
        List<UUID> ids = repo.activeIdsExcept(userId, keepSessionId);
        int n = repo.revokeOthers(userId, keepSessionId, Instant.now(), reason);
        ids.forEach(registry::revokeSession);
        return n;
    }

    @Transactional(readOnly = true)
    public List<View> list(UUID userId, UUID currentSessionId) {
        return repo.findByUserIdAndRevokedAtIsNullAndExpiresAtAfterOrderByLastUsedAtDesc(userId, Instant.now()).stream()
                .map(s -> new View(s.getId(), s.getDeviceLabel(), s.getIpMasked() == null ? "—" : s.getIpMasked(),
                        s.getCreatedAt(), s.getLastUsedAt(), s.getId().equals(currentSessionId))).toList();
    }

    @Scheduled(cron = "0 30 4 * * *")
    @Transactional
    public void purge() { repo.deleteDeadBefore(Instant.now().minus(Duration.ofDays(30))); }

    // ---- helpers ----
    private static String newJti() { return UUID.randomUUID().toString(); }

    static String hash(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

    /** {device label, masked ip} from the current HTTP request (so AuthService's signatures stay unchanged). */
    private String[] describeRequest() {
        try {
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a) {
                HttpServletRequest r = a.getRequest();
                return new String[]{deviceLabel(r.getHeader("User-Agent")), maskIp(ipResolver.resolve(r))};
            }
        } catch (RuntimeException ignored) { /* fall through */ }
        return new String[]{"Unknown device", null};
    }

    static String deviceLabel(String ua) {
        if (ua == null || ua.isBlank()) return "Unknown device";
        String browser = ua.contains("Edg/") ? "Edge" : ua.contains("OPR/") || ua.contains("Opera") ? "Opera"
                : ua.contains("Firefox/") ? "Firefox" : ua.contains("Chrome/") || ua.contains("CriOS") ? "Chrome"
                : ua.contains("Safari/") ? "Safari" : "Browser";
        String os = ua.contains("Windows") ? "Windows" : ua.contains("iPhone") ? "iPhone" : ua.contains("iPad") ? "iPad"
                : ua.contains("Android") ? "Android" : ua.contains("Mac OS") ? "macOS" : ua.contains("CrOS") ? "ChromeOS"
                : ua.contains("Linux") ? "Linux" : "device";
        return browser + " on " + os;
    }

    static String maskIp(String ip) {
        if (ip == null || ip.isBlank()) return null;
        if (ip.contains(":")) { String[] p = ip.split(":"); return p.length >= 2 ? p[0] + ":" + p[1] + "::*" : "*"; }
        String[] p = ip.split("\\.");
        return p.length == 4 ? p[0] + "." + p[1] + ".*.*" : "*";
    }
}
