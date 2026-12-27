package com.stech.schat.controller;

import com.stech.schat.service.WebhookService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Developer-portal API for webhooks (ROLE_DEVELOPER, enforced by the /api/dev/** rule). */
@RestController
@RequestMapping("/api/dev/webhooks")
public class DeveloperWebhookController {

    public record CreateBody(@NotBlank @Size(max = 2048) String url) {}

    private final WebhookService webhooks;

    public DeveloperWebhookController(WebhookService webhooks) { this.webhooks = webhooks; }

    @GetMapping
    public List<WebhookService.View> list(Authentication auth) { return webhooks.list(id(auth)); }

    /** The signing secret is returned once, here, and never again. */
    @PostMapping
    public ResponseEntity<WebhookService.Created> create(Authentication auth, @Valid @RequestBody CreateBody b) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(webhooks.register(id(auth), b.url()));
    }

    @DeleteMapping("/{webhookId}")
    public ResponseEntity<Void> delete(Authentication auth, @PathVariable UUID webhookId) {
        webhooks.delete(id(auth), webhookId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{webhookId}/test")
    public WebhookService.TestResult test(Authentication auth, @PathVariable UUID webhookId) { return webhooks.test(id(auth), webhookId); }

    private static UUID id(Authentication auth) { return UUID.fromString(String.valueOf(auth.getPrincipal())); }
}
