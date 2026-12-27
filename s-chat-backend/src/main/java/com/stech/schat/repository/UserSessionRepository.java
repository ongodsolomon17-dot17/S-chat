package com.stech.schat.repository;

import com.stech.schat.model.UserSession;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserSessionRepository extends JpaRepository<UserSession, UUID> {

    /** Row lock: two tabs refreshing at once are serialised, so rotation/reuse detection is race-free. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM UserSession s WHERE s.id = :id")
    Optional<UserSession> findByIdForUpdate(@Param("id") UUID id);

    List<UserSession> findByUserIdAndRevokedAtIsNullAndExpiresAtAfterOrderByLastUsedAtDesc(UUID userId, Instant now);

    @Modifying
    @Query("UPDATE UserSession s SET s.revokedAt = :now, s.revokedReason = :reason WHERE s.userId = :uid AND s.revokedAt IS NULL")
    int revokeAll(@Param("uid") UUID userId, @Param("now") Instant now, @Param("reason") String reason);

    @Modifying
    @Query("UPDATE UserSession s SET s.revokedAt = :now, s.revokedReason = :reason "
            + "WHERE s.userId = :uid AND s.id <> :keep AND s.revokedAt IS NULL")
    int revokeOthers(@Param("uid") UUID userId, @Param("keep") UUID keep, @Param("now") Instant now, @Param("reason") String reason);

    @Query("SELECT s.id FROM UserSession s WHERE s.userId = :uid AND s.id <> :keep AND s.revokedAt IS NULL")
    List<UUID> activeIdsExcept(@Param("uid") UUID userId, @Param("keep") UUID keep);

    @Query("SELECT s.id FROM UserSession s WHERE s.revokedAt > :since")
    List<UUID> revokedSince(@Param("since") Instant since);

    @Query("SELECT s.id FROM UserSession s WHERE s.userId = :uid AND s.revokedAt IS NULL")
    List<UUID> activeIds(@Param("uid") UUID userId);

    @Modifying
    @Query("DELETE FROM UserSession s WHERE s.expiresAt < :cutoff OR (s.revokedAt IS NOT NULL AND s.revokedAt < :cutoff)")
    int deleteDeadBefore(@Param("cutoff") Instant cutoff);
}
