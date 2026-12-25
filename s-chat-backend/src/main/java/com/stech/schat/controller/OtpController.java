package com.stech.schat.controller;

import com.stech.schat.exception.RateLimitExceededException;
import com.stech.schat.model.RecoveryChannel;
import com.stech.schat.security.AuthRateLimiter;
import com.stech.schat.security.ClientIpResolver;
import com.stech.schat.service.OtpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * OTP provider API. /channels, /send and /verify are public (rate-limited) so a separately hosted
 * interface can call them from the browser. /introspect is for the owner's backend and needs X-OTP-Api-Key.
 */
@RestController
@RequestMapping("/api/otp")
public class OtpController {

    public record SendBody(@NotBlank @Size(max = 254) String destination, @NotNull RecoveryChannel channel,
                           @Size(max = 32) String purpose) {}
    public record VerifyBody(@NotNull UUID requestId,
                             @NotBlank @Pattern(regexp = "^\\d{6}$", message = "Enter the 6-digit code") String code) {}
    public record IntrospectBody(@NotBlank @Size(max = 2048) String token, @Size(max = 254) String destination,
                                 @Size(max = 32) String purpose, Boolean consume) {}

    private final OtpService otp;
    private final AuthRateLimiter limiter;
    private final ClientIpResolver clientIp;

    public OtpController(OtpService otp, AuthRateLimiter limiter, ClientIpResolver clientIp) {
        this.otp = otp;
        this.limiter = limiter;
        this.clientIp = clientIp;
    }

    @GetMapping("/channels")
    public ResponseEntity<Map<String, Object>> channels() {
        List<String> names = otp.availableChannels().stream().map(Enum::name).toList();
        return ResponseEntity.ok(Map.of("channels", names, "codeLength", 6));
    }

    @PostMapping("/send")
    public ResponseEntity<OtpService.SendResult> send(@Valid @RequestBody SendBody body, HttpServletRequest http) {
        limit("send", http);
        return noStore(otp.send(body.channel(), body.destination(), body.purpose()));
    }

    @PostMapping("/verify")
    public ResponseEntity<OtpService.VerifyResult> verify(@Valid @RequestBody VerifyBody body, HttpServletRequest http) {
        limit("verify", http);
        return noStore(otp.verify(body.requestId(), body.code()));
    }

    @PostMapping("/introspect")
    public ResponseEntity<OtpService.Introspection> introspect(
            @RequestHeader(name = "X-OTP-Api-Key", required = false) String apiKey,
            @Valid @RequestBody IntrospectBody body, HttpServletRequest http) {
        if (!otp.serverApiEnabled()) return ResponseEntity.notFound().build();
        limit("introspect", http); // also slows API-key guessing
        if (!otp.isValidApiKey(apiKey)) return ResponseEntity.status(401).build();
        return noStore(otp.introspect(body.token(), body.destination(), body.purpose(), Boolean.TRUE.equals(body.consume())));
    }

    private void limit(String action, HttpServletRequest http) {
        if (!limiter.tryConsume("otp-" + action + ":" + clientIp.resolve(http))) {
            throw new RateLimitExceededException("Too many attempts. Please wait a minute and try again.");
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(body);
    }
}
