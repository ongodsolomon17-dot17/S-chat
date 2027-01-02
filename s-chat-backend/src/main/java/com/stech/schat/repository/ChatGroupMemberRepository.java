package com.stech.schat.repository;

import com.stech.schat.model.ChatGroupMember;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChatGroupMemberRepository extends JpaRepository<ChatGroupMember, UUID> {
    Optional<ChatGroupMember> findByGroupIdAndUserId(UUID groupId, UUID userId);
    boolean existsByGroupIdAndUserId(UUID groupId, UUID userId);
    List<ChatGroupMember> findByGroupIdOrderByJoinedAtAsc(UUID groupId);
    List<ChatGroupMember> findByUserIdOrderByJoinedAtDesc(UUID userId);

    long countByGroupId(UUID groupId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("UPDATE ChatGroupMember m SET m.lastReadAt = :t WHERE m.groupId = :g AND m.userId = :u")
    int markRead(@org.springframework.data.repository.query.Param("g") UUID groupId,
                 @org.springframework.data.repository.query.Param("u") UUID userId,
                 @org.springframework.data.repository.query.Param("t") java.time.Instant t);
}
