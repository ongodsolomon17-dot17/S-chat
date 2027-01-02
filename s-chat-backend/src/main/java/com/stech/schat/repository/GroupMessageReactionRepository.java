package com.stech.schat.repository;

import com.stech.schat.model.GroupMessageReaction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface GroupMessageReactionRepository extends JpaRepository<GroupMessageReaction, GroupMessageReaction.Key> {
    List<GroupMessageReaction> findByMessageIdIn(Collection<UUID> messageIds);
    List<GroupMessageReaction> findByMessageId(UUID messageId);
}
