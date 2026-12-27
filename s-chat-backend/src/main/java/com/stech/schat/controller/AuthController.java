package com.stech.schat.controller;

import com.stech.schat.dto.AuthResponse;
import com.stech.schat.dto.LoginRequest;
import com.stech.schat.dto.RefreshTokenRequest;
import com.stech.schat.dto.SignupRequest;
import com.stech.schat.exception.RateLimitExceededException;
import com.stech.schat.security.AuthRateLimiter;
import com.stech.schat.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.Authentication;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    // Cookie settings are configurable so the cookie can be first-party (SameSite=Lax) once the app and API share a
    // site. "None" is only needed while the frontend and API live on unrelated domains, and Safari blocks those.
    @org.springframework.beans.factory.annotation.Value("${app.auth.cookie.same-site:None}")
    private String cookieSameSite;
    @org.springframework.beans.factory.annotation.Value("${app.auth.cookie.domain:}")
    private String cookieDomain;
    @org.springframework.beans.factory.annotation.Value("${app.jwt.refresh-ttl-days:7}")
    private long refreshTtlDays;

    private final AuthService authService;
    private final AuthRateLimiter rateLimiter;
    private final com.stech.schat.security.ClientIpResolver clientIp;

    public AuthController(AuthService authService, AuthRateLimiter rateLimiter,
                          com.stech.schat.security.ClientIpResolver clientIp) {
        this.authService = authService;
        this.rateLimiter = rateLimiter;
        this.clientIp = clientIp;
    }

    @jakarta.annotation.PostConstruct
    void validateCookieConfig() {
        String v = cookieSameSite == null ? "" : cookieSameSite.trim();
        if (!v.equalsIgnoreCase("None") && !v.equalsIgnoreCase("Lax") && !v.equalsIgnoreCase("Strict")) {
            throw new IllegalStateException("AUTH_COOKIE_SAMESITE must be None, Lax or Strict (got '" + cookieSameSite + "')");
        }
        cookieSameSite = v.substring(0, 1).toUpperCase() + v.substring(1).toLowerCase();
        if (cookieSameSite.equals("None")) {
            org.slf4j.LoggerFactory.getLogger(AuthController.class).warn(
                    "Refresh cookie is SameSite=None (cross-site). Safari and privacy browsers block it, so those users are "
                            + "signed out on reload. Serve the app and API from the same site and set AUTH_COOKIE_SAMESITE=Lax.");
        }
    }

    @PostMapping("/signup")
    public ResponseEntity<AuthResponse> signup(@Valid @RequestBody SignupRequest request, HttpServletRequest http) {
        enforceRateLimit(http);
        AuthResponse response = authService.signup(request);
        return withRefreshCookie(response);
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(
            @RequestHeader(name = "X-S-Chat-Client", required = false) String clientHeader,
            @CookieValue(name = "schat_refresh", required = false) String refreshToken) {
        if (!"web".equals(clientHeader)) return ResponseEntity.status(403).build();
        if (refreshToken == null || refreshToken.isBlank()) {
            return ResponseEntity.status(401).build();
        }
        return withRefreshCookie(authService.refresh(refreshToken));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @RequestHeader(name = "X-S-Chat-Client", required = false) String clientHeader,
            @CookieValue(name = "schat_refresh", required = false) String refreshToken) {
        if (!"web".equals(clientHeader)) return ResponseEntity.status(403).build();
        authService.logout(refreshToken);
        return ResponseEntity.noContent().header("Set-Cookie", clearRefreshCookie().toString()).build();
    }

    @PostMapping("/ws-ticket")
    public ResponseEntity<java.util.Map<String, String>> websocketTicket(
            Authentication authentication,
            @RequestHeader(name = "X-S-Chat-Client", required = false) String clientHeader) {
        if (!"web".equals(clientHeader) || authentication == null) return ResponseEntity.status(403).build();
        UUID userId = UUID.fromString((String) authentication.getPrincipal());
        return ResponseEntity.ok(java.util.Map.of("ticket", authService.issueWebSocketTicket(userId)));
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        enforceRateLimit(http);
        try {
            return withRefreshCookie(authService.login(request));
        } catch (com.stech.schat.exception.TwoFactorRequiredException e) {
            // Password was correct; the client must now ask for the authenticator-app code.
            return ResponseEntity.ok().header("Cache-Control", "no-store")
                    .body(java.util.Map.of("twoFactorRequired", true, "challengeToken", e.getChallengeToken()));
        }
    }

    public record TwoFactorLoginRequest(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 2048) String challengeToken,
                                        @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 20) String code) {}

    @PostMapping("/2fa/verify")
    public ResponseEntity<AuthResponse> verifyTwoFactor(@Valid @RequestBody TwoFactorLoginRequest request, HttpServletRequest http) {
        enforceRateLimit(http);
        return withRefreshCookie(authService.completeTwoFactorLogin(request.challengeToken(), request.code()));
    }

    private ResponseEntity<AuthResponse> withRefreshCookie(AuthResponse response) {
        // Refresh tokens are HttpOnly and never exposed to JavaScript/localStorage.
        String refreshToken = response.refreshToken();
        if (refreshToken == null) return ResponseEntity.ok(response); // grace window: keep the cookie the browser already has
        return ResponseEntity.ok()
                .header("Set-Cookie", refreshCookie(refreshToken).toString())
                .body(response);
    }

    private ResponseCookie refreshCookie(String token) {
        ResponseCookie.ResponseCookieBuilder b = ResponseCookie.from("schat_refresh", token)
                .httpOnly(true).secure(true).sameSite(cookieSameSite)
                .path("/api/auth").maxAge(refreshTtlDays * 24 * 60 * 60);
        if (cookieDomain != null && !cookieDomain.isBlank()) b.domain(cookieDomain.trim());
        return b.build();
    }

    private ResponseCookie clearRefreshCookie() {
        ResponseCookie.ResponseCookieBuilder b = ResponseCookie.from("schat_refresh", "")
                .httpOnly(true).secure(true).sameSite(cookieSameSite)
                .path("/api/auth").maxAge(0);
        if (cookieDomain != null && !cookieDomain.isBlank()) b.domain(cookieDomain.trim());
        return b.build();
    }

    private void enforceRateLimit(HttpServletRequest http) {
        if (!rateLimiter.tryConsume(clientIp.resolve(http))) {
            throw new RateLimitExceededException("Too many attempts. Please wait a minute and try again.");
        }
    }

}
