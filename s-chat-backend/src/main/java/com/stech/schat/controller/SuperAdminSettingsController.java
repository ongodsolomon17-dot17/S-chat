package com.stech.schat.controller;

import com.stech.schat.service.PlatformSettingsService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Super-admin tab: platform feature switches. /api/superadmin/** is already restricted to ROLE_SUPERADMIN in SecurityConfig. */
@RestController
@RequestMapping("/api/superadmin/settings")
public class SuperAdminSettingsController {

    private final PlatformSettingsService settings;

    public SuperAdminSettingsController(PlatformSettingsService settings) { this.settings = settings; }

    @GetMapping
    public List<PlatformSettingsService.Feature> list() { return settings.list(); }

    @PutMapping("/{key}")
    public PlatformSettingsService.Feature set(@PathVariable String key, @RequestBody Map<String, Boolean> body, Authentication auth) {
        if (body == null || body.get("enabled") == null) throw new IllegalArgumentException("enabled is required");
        return settings.set(key, body.get("enabled"), UUID.fromString(String.valueOf(auth.getPrincipal())));
    }
}
