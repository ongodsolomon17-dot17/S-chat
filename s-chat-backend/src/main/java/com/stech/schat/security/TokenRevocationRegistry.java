package com.stech.schat.security;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lets a revoked session / suspended user lose REST access immediately instead of when the 15-minute access token expires.
 * Entries only need to live as long as an access token can (plus a margin), so memory stays tiny.
 * In-memory: correct for a single instance; move to Redis if you scale out.
 */
@Component
public class TokenRevocationRegistry {
    private final Map<UUID, Long> sessions = new ConcurrentHashMap<>();   // sessionId -> forget at (ms)
    private final Map<UUID, long[]> users = new ConcurrentHashMap<>();    // userId -> {revoke tokens issued before (s), forget at (ms)}
    private final long keepMs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.stech.schat.repository.UserSessionRepository sessionRepo;

    /** After a restart, re-learn which sessions were revoked while their access tokens could still be alive. */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    void preload() {
        if (sessionRepo == null) return;
        try {
            sessionRepo.revokedSince(Instant.now().minusMillis(keepMs)).forEach(this::revokeSession);
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(TokenRevocationRegistry.class).warn("Could not preload revoked sessions: {}", e.toString());
        }
    }

    public TokenRevocationRegistry(JwtService jwt) {
        this.keepMs = (jwt.getAccessTokenTtlSeconds() + 120) * 1000;
    }

    public void revokeSession(UUID sessionId) {
        if (sessionId != null) sessions.put(sessionId, System.currentTimeMillis() + keepMs);
    }

    public void revokeUser(UUID userId) {
        if (userId != null) users.put(userId, new long[]{Instant.now().getEpochSecond(), System.currentTimeMillis() + keepMs});
    }

    public boolean isRevoked(UUID sessionId, UUID userId, Date issuedAt) {
        if (sessionId != null && sessions.containsKey(sessionId)) return true;
        long[] u = users.get(userId);
        // Strictly "before": a token minted in the same second as the revocation (a fresh sign-in) stays valid.
        return u != null && issuedAt != null && issuedAt.getTime() / 1000 < u[0];
    }

    @Scheduled(fixedDelay = 300_000)
    void cleanup() {
        long now = System.currentTimeMillis();
        sessions.values().removeIf(t -> t < now);
        users.values().removeIf(v -> v[1] < now);
    }
}
