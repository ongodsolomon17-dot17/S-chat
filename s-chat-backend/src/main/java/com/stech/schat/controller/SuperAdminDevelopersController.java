package com.stech.schat.controller;

import com.stech.schat.service.DeveloperAdminService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Super-admin tab "Developers". /api/superadmin/** is already restricted to ROLE_SUPERADMIN in SecurityConfig. */
@RestController
@RequestMapping("/api/superadmin/developers")
public class SuperAdminDevelopersController {

    private final DeveloperAdminService service;

    public SuperAdminDevelopersController(DeveloperAdminService service) { this.service = service; }

    @GetMapping
    public DeveloperAdminService.DevPage list(@RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page) {
        return service.list(q, page);
    }

    @GetMapping("/{id}")
    public DeveloperAdminService.DevDetail detail(@PathVariable UUID id) { return service.detail(id); }

    @PutMapping("/keys/{keyId}/limit")
    public DeveloperAdminService.KeyRow limit(Authentication auth, @PathVariable UUID keyId, @RequestBody Map<String, Integer> body) {
        if (body == null || body.get("dailyLimit") == null) throw new IllegalArgumentException("dailyLimit is required");
        return service.setLimit(actor(auth), keyId, body.get("dailyLimit"));
    }

    @PostMapping("/{id}/suspend")
    public DeveloperAdminService.DevRow suspend(Authentication auth, @PathVariable UUID id, @RequestBody(required = false) Map<String, String> body) {
        return service.suspend(actor(auth), id, body == null ? null : body.get("reason"));
    }

    @PostMapping("/{id}/restore")
    public DeveloperAdminService.DevRow restore(Authentication auth, @PathVariable UUID id) { return service.restore(actor(auth), id); }

    private static UUID actor(Authentication auth) { return UUID.fromString(String.valueOf(auth.getPrincipal())); }
}
