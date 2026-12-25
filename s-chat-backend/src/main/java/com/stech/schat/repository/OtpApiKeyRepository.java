package com.stech.schat.repository;

import com.stech.schat.model.OtpApiKey;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OtpApiKeyRepository extends JpaRepository<OtpApiKey, UUID> {
    Optional<OtpApiKey> findByKeyHash(String keyHash);
    List<OtpApiKey> findByDeveloperIdOrderByCreatedAtDesc(UUID developerId);
    Optional<OtpApiKey> findByIdAndDeveloperId(UUID id, UUID developerId);
    long countByDeveloperIdAndRevokedAtIsNull(UUID developerId);
}
