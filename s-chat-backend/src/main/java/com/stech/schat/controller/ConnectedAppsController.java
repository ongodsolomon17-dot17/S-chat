package com.stech.schat.controller;

import com.stech.schat.service.ConnectedAppsService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Signed-in users manage which apps may verify them with S-Chat. Requires a normal user token. */
@RestController
@RequestMapping("/api/connected-apps")
public class ConnectedAppsController {

    private final ConnectedAppsService service;

    public ConnectedAppsController(ConnectedAppsService service) { this.service = service; }

    @GetMapping
    public ConnectedAppsService.Overview overview(Authentication auth) { return service.overview(id(auth)); }

    @PutMapping("/settings")
    public ResponseEntity<Void> settings(Authentication auth, @RequestBody Map<String, Boolean> body) {
        if (body == null || body.get("allowVerification") == null) throw new IllegalArgumentException("allowVerification is required");
        service.setAllowVerification(id(auth), body.get("allowVerification"));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{developerId}/block")
    public ResponseEntity<Void> block(Authentication auth, @PathVariable UUID developerId) {
        service.block(id(auth), developerId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{developerId}/block")
    public ResponseEntity<Void> unblock(Authentication auth, @PathVariable UUID developerId) {
        service.unblock(id(auth), developerId);
        return ResponseEntity.noContent().build();
    }

    private static UUID id(Authentication auth) { return UUID.fromString(String.valueOf(auth.getPrincipal())); }
}
