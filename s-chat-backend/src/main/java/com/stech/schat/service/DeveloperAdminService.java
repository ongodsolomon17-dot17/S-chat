package com.stech.schat.service;

import com.stech.schat.model.AdminAuditLog;
import com.stech.schat.model.Developer;
import com.stech.schat.model.OtpApiKey;
import com.stech.schat.repository.*;
import com.stech.schat.security.AuthStateCache;
import com.stech.schat.security.TokenRevocationRegistry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Super-admin tools for developers: look them up, raise key limits, suspend / restore. Every change is audited. */
@Service
public class DeveloperAdminService {

    public record DevRow(UUID id, String email, String name, boolean enabled, boolean emailVerified, Instant createdAt,
                         Instant lastLoginAt, long activeKeys, long codes24h, long codes30d, String suspendedReason) {}
    public record KeyRow(UUID id, String appName, String prefix, int dailyLimit, long sent24h, Instant lastUsedAt, Instant revokedAt) {}
    public record DevDetail(DevRow developer, List<KeyRow> keys) {}
    public record DevPage(List<DevRow> items, int page, int totalPages, long total) {}

    public static final int MAX_LIMIT = 100_000;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DeveloperNotifier notifier;

    private final DeveloperRepository developers;
    private final OtpApiKeyRepository keys;
    private final DmOtpRequestRepository requests;
    private final AdminAuditLogRepository audit;
    private final TokenRevocationRegistry revocations;
    private final AuthStateCache authState;

    public DeveloperAdminService(DeveloperRepository developers, OtpApiKeyRepository keys, DmOtpRequestRepository requests,
                                 AdminAuditLogRepository audit, TokenRevocationRegistry revocations, AuthStateCache authState) {
        this.developers = developers; this.keys = keys; this.requests = requests;
        this.audit = audit; this.revocations = revocations; this.authState = authState;
    }

    @Transactional(readOnly = true)
    public DevPage list(String query, int page) {
        PageRequest pr = PageRequest.of(Math.max(0, page), 20, Sort.by(Sort.Direction.DESC, "createdAt"));
        String q = query == null ? "" : query.trim();
        Page<Developer> p = q.isEmpty() ? developers.findAll(pr)
                : developers.findByEmailContainingIgnoreCaseOrDisplayNameContainingIgnoreCase(q, q, pr);
        return new DevPage(p.getContent().stream().map(this::row).toList(), p.getNumber(), p.getTotalPages(), p.getTotalElements());
    }

    @Transactional(readOnly = true)
    public DevDetail detail(UUID developerId) {
        Developer d = find(developerId);
        Instant day = Instant.now().minus(Duration.ofHours(24));
        List<KeyRow> rows = keys.findByDeveloperIdOrderByCreatedAtDesc(developerId).stream()
                .map(k -> new KeyRow(k.getId(), k.getAppName(), k.getKeyPrefix(), k.getDailyLimit(),
                        requests.countByApiKeyIdAndCreatedAtAfter(k.getId(), day), k.getLastUsedAt(), k.getRevokedAt())).toList();
        return new DevDetail(row(d), rows);
    }

    @Transactional
    public KeyRow setLimit(UUID actor, UUID keyId, int limit) {
        if (limit < 1 || limit > MAX_LIMIT) throw new IllegalArgumentException("Limit must be between 1 and " + MAX_LIMIT);
        OtpApiKey k = keys.findById(keyId).orElseThrow(() -> new IllegalArgumentException("Key not found"));
        int old = k.getDailyLimit();
        k.setDailyLimit(limit);
        keys.save(k);
        audit.save(AdminAuditLog.builder().actorId(actor).action("DEV_KEY_LIMIT").target(k.getDeveloperId() + "/" + k.getId())
                .detail(k.getAppName() + ": " + old + " -> " + limit + " per day").build());
        return new KeyRow(k.getId(), k.getAppName(), k.getKeyPrefix(), limit,
                requests.countByApiKeyIdAndCreatedAtAfter(k.getId(), Instant.now().minus(Duration.ofHours(24))), k.getLastUsedAt(), k.getRevokedAt());
    }

    /** Keys stop working immediately (they require an enabled developer) and the portal session is cut off within seconds. */
    @Transactional
    public DevRow suspend(UUID actor, UUID developerId, String reason) {
        Developer d = find(developerId);
        String r = reason == null || reason.isBlank() ? "Suspended by an administrator" : reason.trim();
        d.setEnabled(false);
        d.setSuspendedAt(Instant.now());
        d.setSuspendedReason(r.length() > 200 ? r.substring(0, 200) : r);
        d.setTokensValidAfter(Instant.now());
        developers.save(d);
        revocations.revokeUser(developerId);
        authState.invalidateDeveloper(developerId);
        audit.save(AdminAuditLog.builder().actorId(actor).action("DEV_SUSPENDED").target(developerId.toString()).detail(d.getSuspendedReason()).build());
        afterCommit(() -> { if (notifier != null) notifier.suspended(d.getEmail(), d.getDisplayName(), d.getSuspendedReason()); });
        return row(d);
    }

    @Transactional
    public DevRow restore(UUID actor, UUID developerId) {
        Developer d = find(developerId);
        d.setEnabled(true);
        d.setSuspendedAt(null);
        d.setSuspendedReason(null);
        developers.save(d);
        authState.invalidateDeveloper(developerId);
        audit.save(AdminAuditLog.builder().actorId(actor).action("DEV_RESTORED").target(developerId.toString()).build());
        afterCommit(() -> { if (notifier != null) notifier.restored(d.getEmail(), d.getDisplayName()); });
        return row(d);
    }

    private static void afterCommit(Runnable r) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { try { r.run(); } catch (RuntimeException ignored) { /* never fail the admin action */ } }
                    });
        } else { r.run(); }
    }

    private Developer find(UUID id) { return developers.findById(id).orElseThrow(() -> new IllegalArgumentException("Developer not found")); }

    private DevRow row(Developer d) {
        Instant now = Instant.now();
        List<OtpApiKey> all = keys.findByDeveloperIdOrderByCreatedAtDesc(d.getId());
        return new DevRow(d.getId(), d.getEmail(), d.getDisplayName(), d.isEnabled(), d.isEmailVerified(), d.getCreatedAt(), d.getLastLoginAt(),
                all.stream().filter(k -> k.getRevokedAt() == null).count(),
                requests.countByDeveloperIdAndCreatedAtAfter(d.getId(), now.minus(Duration.ofHours(24))),
                requests.countByDeveloperIdAndCreatedAtAfter(d.getId(), now.minus(Duration.ofDays(30))), d.getSuspendedReason());
    }
}
