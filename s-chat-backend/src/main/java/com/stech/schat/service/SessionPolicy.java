package com.stech.schat.service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.security.MessageDigest;

/** The refresh-token rotation rules as a pure function, so they can be tested without a database. */
final class SessionPolicy {
    enum Decision { ROTATE, GRACE, REUSE, REVOKED, EXPIRED }

    private SessionPolicy() {}

    /**
     * @param presentedHash hash of the refresh token the client just sent
     * @param grace         window after a rotation in which the PREVIOUS token is tolerated (two tabs refreshing together)
     */
    static Decision decide(boolean revoked, Instant expiresAt, Instant createdAt, Duration maxLife,
                           String currentHash, String prevHash, Instant rotatedAt,
                           String presentedHash, Instant now, Duration grace) {
        if (revoked) return Decision.REVOKED;
        if (expiresAt.isBefore(now) || createdAt.plus(maxLife).isBefore(now)) return Decision.EXPIRED;
        if (same(presentedHash, currentHash)) return Decision.ROTATE;
        if (prevHash != null && rotatedAt != null && same(presentedHash, prevHash)
                && !now.isAfter(rotatedAt.plus(grace))) return Decision.GRACE;
        return Decision.REUSE; // an old or unknown token: it was copied, so the whole session is burned
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
