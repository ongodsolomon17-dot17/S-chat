package com.stech.schat.controller;

import com.stech.schat.service.SessionService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** "Where you're signed in". Lives outside /api/auth/** (which is public), so it always requires a signed-in user. */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private final SessionService sessions;

    public SessionController(SessionService sessions) { this.sessions = sessions; }

    @GetMapping
    public List<SessionService.View> list(Authentication auth) {
        return sessions.list(userId(auth), currentSession(auth));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(Authentication auth, @PathVariable UUID id) {
        sessions.revoke(userId(auth), id, "user_revoked");
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/revoke-others")
    public Map<String, Integer> revokeOthers(Authentication auth) {
        UUID keep = currentSession(auth);
        if (keep == null) throw new IllegalArgumentException("Sign in again to manage your devices");
        return Map.of("revoked", sessions.revokeOthers(userId(auth), keep, "user_revoked"));
    }

    private static UUID userId(Authentication auth) { return UUID.fromString(String.valueOf(auth.getPrincipal())); }

    private static UUID currentSession(Authentication auth) {
        try { return auth.getDetails() == null ? null : UUID.fromString(String.valueOf(auth.getDetails())); }
        catch (IllegalArgumentException e) { return null; }
    }
}
