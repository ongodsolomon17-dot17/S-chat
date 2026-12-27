package com.stech.schat.controller;

import com.stech.schat.model.AdminAuditLog;
import com.stech.schat.repository.AdminAuditLogRepository;
import com.stech.schat.service.SetupStatusService;
import com.stech.schat.service.WebPushService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/** Super-admin "Setup" tab. /api/superadmin/** is already restricted to ROLE_SUPERADMIN in SecurityConfig. */
@RestController
@RequestMapping("/api/superadmin/setup")
public class SuperAdminSetupController {

    private final SetupStatusService setup;
    private final AdminAuditLogRepository audit;

    public SuperAdminSetupController(SetupStatusService setup, AdminAuditLogRepository audit) {
        this.setup = setup;
        this.audit = audit;
    }

    @GetMapping
    public SetupStatusService.Overview overview() { return setup.overview(); }

    /** Generates a VAPID key pair for Web Push. Nothing is stored: the admin pastes the values into the environment. */
    @PostMapping("/vapid-keys")
    public ResponseEntity<Map<String, String>> vapidKeys(Authentication auth) {
        WebPushService.Keys k = WebPushService.generateKeys();
        audit.save(AdminAuditLog.builder().actorId(UUID.fromString(String.valueOf(auth.getPrincipal()))).action("VAPID_KEYS_GENERATED").build());
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(Map.of("PUSH_VAPID_PUBLIC", k.publicKey(), "PUSH_VAPID_PRIVATE", k.privateKey()));
    }
}
