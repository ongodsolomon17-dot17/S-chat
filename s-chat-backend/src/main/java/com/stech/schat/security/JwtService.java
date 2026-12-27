package com.stech.schat.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

@Service
public class JwtService {

    private final SecretKey signingKey;
    private final long accessTokenTtlMs;
    private final long refreshTokenTtlMs;

    public JwtService(
            @Value("${app.jwt.secret}") String secret,
            @Value("${app.jwt.access-ttl-minutes:15}") long accessTtlMinutes,
            @Value("${app.jwt.refresh-ttl-days:7}") long refreshTtlDays
    ) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            // Fail fast on boot rather than silently signing tokens with a weak key
            throw new IllegalStateException(
                    "app.jwt.secret must be set and at least 32 characters. " +
                    "Set the JWT_SECRET environment variable on Render.");
        }
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.accessTokenTtlMs = accessTtlMinutes * 60_000;
        this.refreshTokenTtlMs = refreshTtlDays * 24 * 60 * 60_000;
    }

    public String generateAccessToken(UUID userId, String username, String role) {
        Date now = new Date();
        return Jwts.builder()
                .subject(userId.toString())
                .claim("username", username)
                .claim("role", role)
                .claim("type", "access")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + accessTokenTtlMs))
                .signWith(signingKey)
                .compact();
    }

    public String generateRefreshToken(UUID userId, long refreshTokenVersion) {
        Date now = new Date();
        return Jwts.builder()
                .subject(userId.toString())
                .claim("type", "refresh")
                .claim("ver", refreshTokenVersion)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + refreshTokenTtlMs))
                .signWith(signingKey)
                .compact();
    }

    /** Access token bound to a device session (sid), so that session can be revoked immediately. */
    public String generateAccessToken(UUID userId, String username, String role, UUID sessionId) {
        Date now = new Date();
        return Jwts.builder()
                .subject(userId.toString())
                .claim("username", username)
                .claim("role", role)
                .claim("type", "access")
                .claim("sid", sessionId.toString())
                .issuedAt(now)
                .expiration(new Date(now.getTime() + accessTokenTtlMs))
                .signWith(signingKey)
                .compact();
    }

    /** Refresh token with a session id and a unique jti; the jti rotates on every refresh. */
    public String generateRefreshToken(UUID userId, long refreshTokenVersion, UUID sessionId, String jti) {
        Date now = new Date();
        return Jwts.builder()
                .subject(userId.toString())
                .claim("type", "refresh")
                .claim("ver", refreshTokenVersion)
                .claim("sid", sessionId.toString())
                .id(jti)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + refreshTokenTtlMs))
                .signWith(signingKey)
                .compact();
    }

    public long getAccessTokenTtlSeconds() {
        return accessTokenTtlMs / 1000;
    }

    public String generateWebSocketTicket(UUID userId) {
        Date now = new Date();
        return Jwts.builder()
                .subject(userId.toString())
                .claim("type", "ws")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + 30_000))
                .id(UUID.randomUUID().toString())
                .signWith(signingKey)
                .compact();
    }

    /** Token for the developer portal only. Carries ROLE_DEVELOPER; it cannot call any end-user endpoint. */
    public String generateDeveloperToken(UUID developerId, long ttlSeconds) {
        Date now = new Date();
        return Jwts.builder()
                .subject(developerId.toString())
                .claim("type", "dev")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + ttlSeconds * 1000))
                .id(UUID.randomUUID().toString())
                .signWith(signingKey)
                .compact();
    }

    /** Proof that the password step succeeded; only good for completing the authenticator-app step. */
    public String generateTwoFactorChallenge(UUID userId, long ttlSeconds) {
        Date now = new Date();
        return Jwts.builder()
                .subject(userId.toString())
                .claim("type", "2fa")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + ttlSeconds * 1000))
                .id(UUID.randomUUID().toString())
                .signWith(signingKey)
                .compact();
    }

    /** Short-lived proof that an OTP was verified. Only OtpService accepts it; JwtAuthFilter ignores any non-"access" type. */
    public String generateOtpToken(UUID otpRequestId, long ttlSeconds) {
        Date now = new Date();
        return Jwts.builder()
                .subject(otpRequestId.toString())
                .claim("type", "otp")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + ttlSeconds * 1000))
                .id(UUID.randomUUID().toString())
                .signWith(signingKey)
                .compact();
    }

    /** Throws JwtException/subclasses if invalid or expired — callers should catch and reject the request. */
    public Claims parseAndValidate(String token) {
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
