package com.stech.schat.repository;

import com.stech.schat.model.DmOtpRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DmOtpRequestRepository extends JpaRepository<DmOtpRequest, UUID> {
    long countByApiKeyIdAndCreatedAtAfter(UUID apiKeyId, Instant after);
    long countByApiKeyIdAndVerifiedAtAfter(UUID apiKeyId, Instant after);
    long countByUserIdAndCreatedAtAfter(UUID userId, Instant after);
    long countByDeveloperIdAndCreatedAtAfter(UUID developerId, Instant after);
    Optional<DmOtpRequest> findFirstByApiKeyIdAndUserIdOrderByCreatedAtDesc(UUID apiKeyId, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM DmOtpRequest r WHERE r.id = :id")
    Optional<DmOtpRequest> findByIdForUpdate(@Param("id") UUID id);

    /** Codes that were used or have expired and whose chat message still shows the code. */
    @Query("SELECT r FROM DmOtpRequest r WHERE r.scrubbedAt IS NULL AND r.messageId IS NOT NULL "
            + "AND (r.verifiedAt IS NOT NULL OR r.expiresAt < :now)")
    List<DmOtpRequest> findScrubbable(@Param("now") Instant now, Pageable page);

    @Modifying
    @Query("DELETE FROM DmOtpRequest r WHERE r.createdAt < :cutoff")
    int deleteCreatedBefore(@Param("cutoff") Instant cutoff);
}
