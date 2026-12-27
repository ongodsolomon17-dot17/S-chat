package com.stech.schat.security;

import java.time.Instant;
import java.util.Date;

/** The access-token acceptance rules as a pure function (easy to test): returns why a token is refused, or null if it is fine. */
final class TokenGate {
    private TokenGate() {}

    static String denyReason(boolean exists, boolean active, String currentRole, Instant validAfter, String claimRole, Date issuedAt) {
        if (!exists || !active) return "Account unavailable";
        // A role change (promotion or demotion) must not wait for the old token to expire. The client refreshes and gets a fresh one.
        if (claimRole != null && currentRole != null && !claimRole.equals(currentRole)) return "Session updated. Please sign in again.";
        // Strictly "before": a token minted in the same second as the revocation (a fresh sign-in) stays valid.
        if (validAfter != null && issuedAt != null && issuedAt.getTime() / 1000 < validAfter.getEpochSecond()) {
            return "Session ended. Please sign in again.";
        }
        return null;
    }
}
