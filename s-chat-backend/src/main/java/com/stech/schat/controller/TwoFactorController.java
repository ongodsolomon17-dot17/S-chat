package com.stech.schat.controller;

import com.stech.schat.service.TwoFactorService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Manage the authenticator app for the signed-in user. */
@RestController
@RequestMapping("/api/2fa")
public class TwoFactorController {

    public record CodeBody(@NotBlank @Size(max = 20) String code) {}
    public record DisableBody(@NotBlank @Size(max = 72) String password, @NotBlank @Size(max = 20) String code) {}

    private final TwoFactorService twoFactor;

    public TwoFactorController(TwoFactorService twoFactor) { this.twoFactor = twoFactor; }

    @GetMapping("/status")
    public TwoFactorService.Status status(Authentication auth) { return twoFactor.status(id(auth)); }

    @PostMapping("/setup")
    public ResponseEntity<TwoFactorService.Setup> setup(Authentication auth) {
        return noStore(twoFactor.beginSetup(id(auth)));
    }

    @PostMapping("/confirm")
    public ResponseEntity<Map<String, List<String>>> confirm(Authentication auth, @Valid @RequestBody CodeBody b) {
        return noStore(Map.of("backupCodes", twoFactor.confirmSetup(id(auth), b.code())));
    }

    @PostMapping("/disable")
    public ResponseEntity<Void> disable(Authentication auth, @Valid @RequestBody DisableBody b) {
        twoFactor.disable(id(auth), b.password(), b.code());
        return ResponseEntity.noContent().build();
    }

    private static UUID id(Authentication auth) { return UUID.fromString(String.valueOf(auth.getPrincipal())); }

    private static <T> ResponseEntity<T> noStore(T body) { return ResponseEntity.ok().header("Cache-Control", "no-store").body(body); }
}
