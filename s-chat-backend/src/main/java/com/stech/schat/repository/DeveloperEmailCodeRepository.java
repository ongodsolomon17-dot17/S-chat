package com.stech.schat.repository;

import com.stech.schat.model.DeveloperEmailCode;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface DeveloperEmailCodeRepository extends JpaRepository<DeveloperEmailCode, UUID> {
    Optional<DeveloperEmailCode> findFirstByDeveloperIdAndKindOrderByCreatedAtDesc(UUID developerId, String kind);
    long countByDeveloperIdAndKindAndCreatedAtAfter(UUID developerId, String kind, Instant after);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM DeveloperEmailCode c WHERE c.id = :id")
    Optional<DeveloperEmailCode> findByIdForUpdate(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE DeveloperEmailCode c SET c.consumedAt = :now WHERE c.developerId = :dev AND c.kind = :kind AND c.consumedAt IS NULL")
    int consumeActive(@Param("dev") UUID developerId, @Param("kind") String kind, @Param("now") Instant now);

    @Modifying
    @Query("DELETE FROM DeveloperEmailCode c WHERE c.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") Instant cutoff);
}
