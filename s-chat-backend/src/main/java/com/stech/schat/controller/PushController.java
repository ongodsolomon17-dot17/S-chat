package com.stech.schat.controller;

import com.stech.schat.service.WebPushService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Browser notification subscriptions for the signed-in user. When Web Push isn't configured, /config says so and the UI hides the card. */
@RestController
@RequestMapping("/api/push")
public class PushController {

    public record SubscribeBody(@NotBlank @Size(max = 2048) String endpoint, @NotBlank @Size(max = 128) String p256dh, @NotBlank @Size(max = 64) String auth) {}
    public record UnsubscribeBody(@NotBlank @Size(max = 2048) String endpoint) {}

    private final WebPushService push;

    public PushController(WebPushService push) { this.push = push; }

    @GetMapping("/config")
    public Map<String, Object> config() {
        return push.isConfigured() ? Map.of("enabled", true, "publicKey", push.publicKey()) : Map.of("enabled", false);
    }

    @PostMapping("/subscribe")
    public ResponseEntity<Void> subscribe(Authentication auth, @Valid @RequestBody SubscribeBody b, HttpServletRequest http) {
        push.subscribe(id(auth), b.endpoint(), b.p256dh(), b.auth(), http.getHeader("User-Agent"));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/unsubscribe")
    public ResponseEntity<Void> unsubscribe(Authentication auth, @Valid @RequestBody UnsubscribeBody b) {
        push.unsubscribe(id(auth), b.endpoint());
        return ResponseEntity.noContent().build();
    }

    private static UUID id(Authentication auth) { return UUID.fromString(String.valueOf(auth.getPrincipal())); }
}
