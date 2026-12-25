package com.stech.schat.controller;

import com.stech.schat.exception.RateLimitExceededException;
import com.stech.schat.security.AuthRateLimiter;
import com.stech.schat.security.ClientIpResolver;
import com.stech.schat.service.DeveloperService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Developer portal API: sign up, sign in, manage API keys. Sign-in returns a developer-only token (ROLE_DEVELOPER). */
@RestController
@RequestMapping("/api/dev")
public class DeveloperController {

    public record SignupBody(@NotBlank @Email @Size(max = 255) String email,
                             @NotBlank @Size(min = 10, max = 72, message = "Password must be 10-72 characters")
                             @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).+$", message = "Password needs letters and numbers") String password,
                             @NotBlank @Size(min = 2, max = 80) String name) {}
    public record LoginBody(@NotBlank @Size(max = 255) String email, @NotBlank @Size(max = 72) String password) {}
    public record KeyBody(@NotBlank @Size(max = 40) String appName) {}

    private final DeveloperService developers;
    private final AuthRateLimiter limiter;
    private final ClientIpResolver clientIp;

    public DeveloperController(DeveloperService developers, AuthRateLimiter limiter, ClientIpResolver clientIp) {
        this.developers = developers;
        this.limiter = limiter;
        this.clientIp = clientIp;
    }

    @PostMapping("/auth/signup")
    public ResponseEntity<DeveloperService.Session> signup(@Valid @RequestBody SignupBody b, HttpServletRequest http) {
        limit("signup", http);
        return noStore(developers.signup(b.email(), b.password(), b.name()));
    }

    @PostMapping("/auth/login")
    public ResponseEntity<DeveloperService.Session> login(@Valid @RequestBody LoginBody b, HttpServletRequest http) {
        limit("login", http);
        return noStore(developers.login(b.email(), b.password()));
    }

    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth) { return developers.me(id(auth)); }

    @GetMapping("/keys")
    public List<DeveloperService.KeyView> keys(Authentication auth) { return developers.listKeys(id(auth)); }

    @PostMapping("/keys")
    public ResponseEntity<DeveloperService.CreatedKey> create(Authentication auth, @Valid @RequestBody KeyBody b) {
        return noStore(developers.createKey(id(auth), b.appName()));
    }

    @DeleteMapping("/keys/{keyId}")
    public ResponseEntity<Void> revoke(Authentication auth, @PathVariable UUID keyId) {
        developers.revokeKey(id(auth), keyId);
        return ResponseEntity.noContent().build();
    }

    private static UUID id(Authentication auth) { return UUID.fromString(String.valueOf(auth.getPrincipal())); }

    private void limit(String action, HttpServletRequest http) {
        if (!limiter.tryConsume("dev-" + action + ":" + clientIp.resolve(http))) {
            throw new RateLimitExceededException("Too many attempts. Please wait a minute and try again.");
        }
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(body);
    }
}
