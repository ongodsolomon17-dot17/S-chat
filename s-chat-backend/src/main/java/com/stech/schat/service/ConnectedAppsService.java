package com.stech.schat.service;

import com.stech.schat.model.User;
import com.stech.schat.model.UserBlockedDeveloper;
import com.stech.schat.repository.UserBlockedDeveloperRepository;
import com.stech.schat.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** What a person controls about apps that verify them with S-Chat. */
@Service
public class ConnectedAppsService {

    public record AppView(UUID developerId, String appName, long codesLast90d, Instant lastSentAt, boolean blocked) {}
    public record Overview(boolean allowVerification, List<AppView> apps) {}

    private final UserBlockedDeveloperRepository blocks;
    private final UserRepository users;

    public ConnectedAppsService(UserBlockedDeveloperRepository blocks, UserRepository users) {
        this.blocks = blocks;
        this.users = users;
    }

    @Transactional(readOnly = true)
    public Overview overview(UUID userId) {
        User u = users.findById(userId).orElseThrow();
        Map<UUID, AppView> byDev = new LinkedHashMap<>();
        Set<UUID> blocked = new HashSet<>();
        blocks.findByUserIdOrderByBlockedAtDesc(userId).forEach(b -> blocked.add(b.getDeveloperId()));
        for (Object[] r : blocks.recentApps(userId, Instant.now().minus(Duration.ofDays(90)))) {
            UUID dev = (UUID) r[0];
            byDev.merge(dev, new AppView(dev, (String) r[1], ((Number) r[2]).longValue(), (Instant) r[3], blocked.contains(dev)),
                    (a, b) -> a.lastSentAt().isAfter(b.lastSentAt()) ? new AppView(dev, a.appName(), a.codesLast90d() + b.codesLast90d(), a.lastSentAt(), a.blocked())
                            : new AppView(dev, b.appName(), a.codesLast90d() + b.codesLast90d(), b.lastSentAt(), b.blocked()));
        }
        // Blocked developers that haven't sent anything recently still need an "Unblock" button.
        blocks.findByUserIdOrderByBlockedAtDesc(userId).forEach(b ->
                byDev.putIfAbsent(b.getDeveloperId(), new AppView(b.getDeveloperId(), b.getAppName(), 0, null, true)));
        return new Overview(u.isOtpDmEnabled(), new ArrayList<>(byDev.values()));
    }

    @Transactional
    public void setAllowVerification(UUID userId, boolean allow) {
        User u = users.findById(userId).orElseThrow();
        u.setOtpDmEnabled(allow);
        users.save(u);
    }

    @Transactional
    public void block(UUID userId, UUID developerId) {
        String name = blocks.recentApps(userId, Instant.now().minus(Duration.ofDays(365))).stream()
                .filter(r -> developerId.equals(r[0])).map(r -> (String) r[1]).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("That app hasn't sent you a code"));
        if (!blocks.existsByUserIdAndDeveloperId(userId, developerId)) {
            blocks.save(UserBlockedDeveloper.builder().userId(userId).developerId(developerId).appName(name).blockedAt(Instant.now()).build());
        }
    }

    @Transactional
    public void unblock(UUID userId, UUID developerId) { blocks.deleteByUserIdAndDeveloperId(userId, developerId); }
}
