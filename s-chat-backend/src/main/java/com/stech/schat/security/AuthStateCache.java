package com.stech.schat.security;

import com.stech.schat.repository.DeveloperRepository;
import com.stech.schat.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Short-lived (20 s) cache of "is this account still allowed, what is its role, and since when are old tokens void".
 * The filter consults it on every request, so a suspended/deleted/demoted account or a password change is honoured within
 * seconds on every instance and even right after a restart (the state lives in the database, not in memory).
 */
@Component
public class AuthStateCache {

    public record State(boolean exists, boolean active, String role, Instant validAfter) {}
    private record Entry(State state, long loadedAt) {}

    private static final Logger log = LoggerFactory.getLogger(AuthStateCache.class);
    private static final long TTL_MS = 20_000;
    private static final int MAX_ENTRIES = 20_000;

    private final UserRepository users;
    private final DeveloperRepository developers;
    private final Map<UUID, Entry> userCache = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> devCache = new ConcurrentHashMap<>();

    public AuthStateCache(UserRepository users, DeveloperRepository developers) {
        this.users = users;
        this.developers = developers;
    }

    public State user(UUID id) {
        return get(userCache, id, () -> users.findById(id)
                .map(u -> new State(true, !u.isDeleted() && u.isAccountEnabled(), u.getRole().name(), u.getTokensValidAfter()))
                .orElse(new State(false, false, null, null)));
    }

    public State developer(UUID id) {
        return get(devCache, id, () -> developers.findById(id)
                .map(d -> new State(true, d.isEnabled(), null, d.getTokensValidAfter()))
                .orElse(new State(false, false, null, null)));
    }

    public void invalidateUser(UUID id) { userCache.remove(id); }
    public void invalidateDeveloper(UUID id) { devCache.remove(id); }

    /** Returns null only when the database can't be read and nothing is cached: the caller then falls back to the token alone. */
    private State get(Map<UUID, Entry> cache, UUID id, Supplier<State> loader) {
        long now = System.currentTimeMillis();
        Entry e = cache.get(id);
        if (e != null && now - e.loadedAt() < TTL_MS) return e.state();
        try {
            State s = loader.get();
            if (cache.size() > MAX_ENTRIES) cache.clear();
            cache.put(id, new Entry(s, now));
            return s;
        } catch (RuntimeException ex) {
            log.warn("Could not read account state ({}); using the last known value", ex.toString());
            return e != null ? e.state() : null;
        }
    }
}
