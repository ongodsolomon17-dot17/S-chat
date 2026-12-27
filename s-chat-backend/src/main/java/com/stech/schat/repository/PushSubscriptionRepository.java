package com.stech.schat.repository;

import com.stech.schat.model.PushSubscription;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, UUID> {
    List<PushSubscription> findByUserId(UUID userId);
    List<PushSubscription> findByUserIdOrderByCreatedAtAsc(UUID userId);
    Optional<PushSubscription> findByEndpoint(String endpoint);
    long countByUserId(UUID userId);

    @Transactional void deleteByEndpoint(String endpoint);
    @Transactional void deleteByUserIdAndEndpoint(UUID userId, String endpoint);
}
