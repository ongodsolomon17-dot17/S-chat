package com.stech.schat.controller;

import com.stech.schat.model.OtpApiKey;
import com.stech.schat.security.AuthRateLimiter;
import com.stech.schat.security.ClientIpResolver;
import com.stech.schat.security.UserActionRateLimiter;
import com.stech.schat.service.DeveloperService;
import com.stech.schat.service.DmOtpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Public developer API, called from the developer's SERVER with "Authorization: Bearer schat_sk_...".
 * Never ship an API key in browser or mobile code.
 */
@RestController
@RequestMapping("/api/v1/otp")
public class DmOtpController {

    public record SendBody(@NotBlank @Size(max = 70) String user, @Size(max = 32) String purpose) {}
    public record VerifyBody(@NotNull UUID requestId,
                             @NotBlank @Pattern(regexp = "^\\d{6}$", message = "code must be 6 digits") String code) {}

    private final DeveloperService developers;
    private final DmOtpService otp;
    private final AuthRateLimiter badKeyLimiter;
    private final UserActionRateLimiter actionLimiter;
    private final ClientIpResolver clientIp;

    public DmOtpController(DeveloperService developers, DmOtpService otp, AuthRateLimiter badKeyLimiter,
                           UserActionRateLimiter actionLimiter, ClientIpResolver clientIp) {
        this.developers = developers;
        this.otp = otp;
        this.badKeyLimiter = badKeyLimiter;
        this.actionLimiter = actionLimiter;
        this.clientIp = clientIp;
    }

    @PostMapping("/send")
    public ResponseEntity<?> send(@RequestHeader(name = "Authorization", required = false) String auth,
                                  @Valid @RequestBody SendBody body, HttpServletRequest http) {
        OtpApiKey key = developers.authenticateKey(auth).orElse(null);
        if (key == null) return badKey(http);
        if (!actionLimiter.tryConsume("otpv1-send", key.getId(), 60)) return err(429, "rate_limited", "Slow down: max 60 requests per minute per key.");
        try {
            return ok(otp.send(key, body.user(), body.purpose()));
        } catch (DmOtpService.DmOtpException e) {
            return err(e.status, e.code, e.getMessage());
        }
    }

    @PostMapping("/verify")
    public ResponseEntity<?> verify(@RequestHeader(name = "Authorization", required = false) String auth,
                                    @Valid @RequestBody VerifyBody body, HttpServletRequest http) {
        OtpApiKey key = developers.authenticateKey(auth).orElse(null);
        if (key == null) return badKey(http);
        if (!actionLimiter.tryConsume("otpv1-verify", key.getId(), 120)) return err(429, "rate_limited", "Slow down: max 120 requests per minute per key.");
        return ok(otp.verify(key, body.requestId(), body.code()));
    }

    private ResponseEntity<?> badKey(HttpServletRequest http) {
        // Only failures consume the per-IP budget, so legitimate server traffic is never throttled by it.
        if (!badKeyLimiter.tryConsume("otpv1-badkey:" + clientIp.resolve(http))) return err(429, "rate_limited", "Too many invalid API keys.");
        return err(401, "invalid_api_key", "Missing, invalid or revoked API key.");
    }

    private static ResponseEntity<?> ok(Object body) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(body);
    }

    private static ResponseEntity<?> err(int status, String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", code);
        m.put("message", message);
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(m);
    }
}
