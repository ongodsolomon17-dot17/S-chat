package com.stech.schat.repository;

import com.stech.schat.model.ChatGroupMessage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface ChatGroupMessageRepository extends JpaRepository<ChatGroupMessage, UUID> {
    Page<ChatGroupMessage> findByGroupIdOrderBySentAtDesc(UUID groupId, Pageable pageable);

    java.util.Optional<ChatGroupMessage> findBySenderIdAndClientMsgId(UUID senderId, String clientMsgId);

    java.util.Optional<ChatGroupMessage> findFirstByGroupIdOrderBySentAtDesc(UUID groupId);

    @org.springframework.data.jpa.repository.Query("SELECT COUNT(m) FROM ChatGroupMessage m WHERE m.groupId = :g AND m.sentAt > :since AND m.senderId <> :me AND m.deletedAt IS NULL")
    long countUnread(@org.springframework.data.repository.query.Param("g") UUID groupId,
                     @org.springframework.data.repository.query.Param("since") java.time.Instant since,
                     @org.springframework.data.repository.query.Param("me") UUID me);
}
