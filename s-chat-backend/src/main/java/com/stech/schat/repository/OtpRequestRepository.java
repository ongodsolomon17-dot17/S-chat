package com.stech.schat.repository;

import com.stech.schat.model.OtpRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface OtpRequestRepository extends JpaRepository<OtpRequest, UUID> {

    Optional<OtpRequest> findFirstByDestinationHashOrderByCreatedAtDesc(String destinationHash);

    long countByDestinationHashAndCreatedAtAfter(String destinationHash, Instant after);

    /** Row lock: parallel guesses cannot bypass the attempt limit, and a token cannot be consumed twice. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM OtpRequest r WHERE r.id = :id")
    Optional<OtpRequest> findByIdForUpdate(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE OtpRequest r SET r.consumedAt = :now WHERE r.destinationHash = :h AND r.purpose = :p "
            + "AND r.consumedAt IS NULL AND r.verifiedAt IS NULL")
    int consumeActive(@Param("h") String destinationHash, @Param("p") String purpose, @Param("now") Instant now);

    @Modifying
    @Query("DELETE FROM OtpRequest r WHERE r.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") Instant cutoff);
}
