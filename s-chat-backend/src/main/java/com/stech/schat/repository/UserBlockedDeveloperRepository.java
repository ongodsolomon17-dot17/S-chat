package com.stech.schat.repository;

import com.stech.schat.model.UserBlockedDeveloper;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface UserBlockedDeveloperRepository extends JpaRepository<UserBlockedDeveloper, UserBlockedDeveloper.Key> {
    boolean existsByUserIdAndDeveloperId(UUID userId, UUID developerId);
    List<UserBlockedDeveloper> findByUserIdOrderByBlockedAtDesc(UUID userId);
    void deleteByUserIdAndDeveloperId(UUID userId, UUID developerId);

    /** Apps that sent this person a code recently: {developerId, appName, count, lastSentAt}. */
    @Query("SELECT r.developerId, k.appName, COUNT(r), MAX(r.createdAt) FROM DmOtpRequest r "
            + "JOIN OtpApiKey k ON k.id = r.apiKeyId WHERE r.userId = :uid AND r.createdAt > :since "
            + "GROUP BY r.developerId, k.appName ORDER BY MAX(r.createdAt) DESC")
    List<Object[]> recentApps(@Param("uid") UUID userId, @Param("since") Instant since);
}
