package com.stech.schat.service;

import com.stech.schat.model.AdminAuditLog;
import com.stech.schat.model.PlatformSetting;
import com.stech.schat.repository.AdminAuditLogRepository;
import com.stech.schat.repository.PlatformSettingRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/** Feature switches controlled from the super-admin tab. Every feature is OFF until a super admin turns it on. */
@Service
public class PlatformSettingsService {

    public static final String DEV_EMAIL = "dev_email_verification";
    public static final String AUTH_APP = "authenticator_app";

    public record Feature(String key, String label, String description, boolean enabled) {}

    private static final Logger log = LoggerFactory.getLogger(PlatformSettingsService.class);
    private static final Map<String, String[]> FEATURES = new LinkedHashMap<>();
    static {
        FEATURES.put(DEV_EMAIL, new String[]{"Developer email verification & password reset",
                "Developers must verify their email (6-digit code) before creating API keys, and can reset a forgotten password by email. Needs the email provider (Resend) configured."});
        FEATURES.put(AUTH_APP, new String[]{"Authenticator app (2-step verification)",
                "Lets users protect sign-in with a code from an authenticator app (Google Authenticator, Authy, 1Password…). Turning it off pauses enforcement for everyone."});
    }

    private final PlatformSettingRepository repo;
    private final AdminAuditLogRepository audit;
    private volatile Map<String, Boolean> cache = Map.of();

    public PlatformSettingsService(PlatformSettingRepository repo, AdminAuditLogRepository audit) {
        this.repo = repo;
        this.audit = audit;
    }

    @PostConstruct
    void init() { refresh(); }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    void refresh() {
        try {
            Map<String, Boolean> m = new HashMap<>();
            repo.findAll().forEach(s -> m.put(s.getKey(), s.isEnabled()));
            cache = Map.copyOf(m);
        } catch (Exception e) {
            log.warn("Could not refresh platform settings (keeping the last known values): {}", e.toString());
        }
    }

    public boolean isEnabled(String key) { return cache.getOrDefault(key, false); }

    public List<Feature> list() {
        List<Feature> out = new ArrayList<>();
        FEATURES.forEach((k, v) -> out.add(new Feature(k, v[0], v[1], isEnabled(k))));
        return out;
    }

    @Transactional
    public Feature set(String key, boolean enabled, UUID actorId) {
        String[] def = FEATURES.get(key);
        if (def == null) throw new IllegalArgumentException("Unknown feature");
        PlatformSetting s = repo.findById(key).orElseGet(() -> PlatformSetting.builder().key(key).build());
        s.setEnabled(enabled);
        s.setUpdatedAt(Instant.now());
        s.setUpdatedBy(actorId);
        repo.save(s);
        audit.save(AdminAuditLog.builder().actorId(actorId).action(enabled ? "FEATURE_ENABLED" : "FEATURE_DISABLED").target(key).build());
        Map<String, Boolean> m = new HashMap<>(cache);
        m.put(key, enabled);
        cache = Map.copyOf(m);
        return new Feature(key, def[0], def[1], enabled);
    }
}
