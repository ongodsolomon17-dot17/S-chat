package com.stech.schat.repository;

import com.stech.schat.model.DeveloperWebhook;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DeveloperWebhookRepository extends JpaRepository<DeveloperWebhook, UUID> {
    List<DeveloperWebhook> findByDeveloperIdOrderByCreatedAtDesc(UUID developerId);
    List<DeveloperWebhook> findByDeveloperIdAndEnabledTrue(UUID developerId);
    Optional<DeveloperWebhook> findByIdAndDeveloperId(UUID id, UUID developerId);
    long countByDeveloperId(UUID developerId);
}
