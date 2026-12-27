package com.stech.schat.service;

import com.stech.schat.dto.ChatListItemDto;
import com.stech.schat.dto.ChatMessageDto;
import com.stech.schat.dto.FriendRequestDto;
import com.stech.schat.dto.MessageSearchResultDto;
import com.stech.schat.dto.UserSummaryDto;
import com.stech.schat.model.User;
import com.stech.schat.dto.ReactionSummaryDto;
import com.stech.schat.dto.ReplyPreviewDto;
import com.stech.schat.dto.StatusReplyPreviewDto;
import com.stech.schat.exception.ForbiddenActionException;
import com.stech.schat.exception.ResourceNotFoundException;
import com.stech.schat.model.ChatMessage;
import com.stech.schat.model.MessageHiddenFor;
import com.stech.schat.model.MessageReaction;
import com.stech.schat.repository.ChatMessageRepository;
import com.stech.schat.repository.MessageHiddenForRepository;
import com.stech.schat.repository.MessageReactionRepository;
import com.stech.schat.repository.StatusPostRepository;
import com.stech.schat.repository.UserRepository;
import com.stech.schat.websocket.WebSocketSessionRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class ChatService {

    /**
     * The 6 quick-pick reactions shown directly on the composer/bubble hover menu — the
     * "+" button next to them opens a full emoji picker, so any real emoji is now a valid
     * reaction. This is no longer a strict allowlist, just a "is this plausibly an emoji,
     * not arbitrary text" guard: reject anything made up solely of letters/digits/basic
     * punctuation, since genuine emoji always include at least one codepoint outside that
     * range (any category other than \p{L}/\p{N}/whitespace/basic punctuation).
     */
    private static final Set<String> QUICK_REACTIONS = Set.of("❤️", "😂", "👍", "😮", "😢", "🙏");
    private static final Pattern PLAIN_TEXT_PATTERN = Pattern.compile("^[\\p{L}\\p{N}\\s.,!?'\"-]+$");
    private static final int REPLY_SNIPPET_MAX = 120;
    private static final String DELETED_PLACEHOLDER = "This message was deleted";

    private final ChatMessageRepository chatMessageRepository;
    private final MessageReactionRepository messageReactionRepository;
    private final MessageHiddenForRepository messageHiddenForRepository;
    private final StatusPostRepository statusPostRepository;
    private final UserRepository userRepository;
    private final FriendService friendService;
    private final WebSocketSessionRegistry sessionRegistry;

    @Value("${app.chat.edit-window-minutes:15}")
    private long editWindowMinutes;
    private final StorageService storageService;

    // Field-injected so the constructor stays unchanged.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SystemSender systemSender;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WebPushService webPush;

    public ChatService(ChatMessageRepository chatMessageRepository,
                        MessageReactionRepository messageReactionRepository,
                        MessageHiddenForRepository messageHiddenForRepository,
                        StatusPostRepository statusPostRepository,
                        UserRepository userRepository,
                        FriendService friendService,
                        WebSocketSessionRegistry sessionRegistry,
                        StorageService storageService) {
        this.chatMessageRepository = chatMessageRepository;
        this.messageReactionRepository = messageReactionRepository;
        this.messageHiddenForRepository = messageHiddenForRepository;
        this.statusPostRepository = statusPostRepository;
        this.userRepository = userRepository;
        this.friendService = friendService;
        this.sessionRegistry = sessionRegistry;
        this.storageService = storageService;
    }

    @Transactional
    public ChatMessageDto sendMessage(UUID senderId, UUID receiverId, String content, String attachmentUrl,
                                       UUID replyToMessageId, UUID replyToStatusId) {
        return sendMessage(senderId, receiverId, content, attachmentUrl, replyToMessageId, replyToStatusId, null);
    }

    /** Id of the message this client id already produced, if any (so a retried send is acknowledged instead of duplicated). */
    @Transactional(readOnly = true)
    public java.util.Optional<UUID> findIdByClientMessageId(UUID senderId, String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) return java.util.Optional.empty();
        return chatMessageRepository.findBySenderIdAndClientMsgId(senderId, clientMessageId).map(ChatMessage::getId);
    }

    @Transactional
    public ChatMessageDto sendMessage(UUID senderId, UUID receiverId, String content, String attachmentUrl,
                                       UUID replyToMessageId, UUID replyToStatusId, String clientMessageId) {
        // Only friends can message each other — this is enforced here, not just in the UI,
        // since the WebSocket handler, the status-reply flow, and any REST fallback all
        // funnel through this method.
        if (systemSender != null && systemSender.isSystem(receiverId)) {
            throw new ForbiddenActionException("S-Chat Verify is automated and can't receive replies");
        }
        if (!friendService.areFriends(senderId, receiverId)) {
            throw new ForbiddenActionException("You can only message users you're friends with");
        }
        String safeContent = content == null ? "" : content.trim();
        if (safeContent.length() > 5000) throw new IllegalArgumentException("Message is too long");
        if (attachmentUrl != null) {
            if (attachmentUrl.length() > 512 || !storageService.isManagedUrl(attachmentUrl)) {
                throw new IllegalArgumentException("Invalid attachment");
            }
        }
        if (safeContent.isBlank() && attachmentUrl == null) {
            throw new IllegalArgumentException("Message cannot be empty");
        }

        ChatMessage replyTarget = null;
        if (replyToMessageId != null) {
            replyTarget = chatMessageRepository.findById(replyToMessageId)
                    .orElseThrow(() -> new ResourceNotFoundException("Message being replied to no longer exists"));
            boolean sameConversation =
                    (replyTarget.getSenderId().equals(senderId) && replyTarget.getReceiverId().equals(receiverId)) ||
                    (replyTarget.getSenderId().equals(receiverId) && replyTarget.getReceiverId().equals(senderId));
            if (!sameConversation) {
                throw new ForbiddenActionException("You can only reply to a message in this conversation");
            }
        }

        ChatMessage message = ChatMessage.builder()
                .senderId(senderId)
                .receiverId(receiverId)
                .content(safeContent)
                .attachmentUrl(attachmentUrl)
                .replyToMessageId(replyToMessageId)
                .replyToStatusId(replyToStatusId)
                .clientMsgId(clientMessageId)
                .build();

        chatMessageRepository.save(message);
        return toDto(message, replyTarget, List.of(), senderId);
    }

    @Transactional
    public void markDelivered(UUID messageId) {
        chatMessageRepository.findById(messageId).ifPresent(m -> {
            m.setDeliveredAt(Instant.now());
            chatMessageRepository.save(m);
        });
    }

    /**
     * Pushes a realtime frame to the *other* participant of a message if they're online,
     * and marks the message delivered when that happens. Shared by the WebSocket "chat"
     * flow and any REST-triggered send (e.g. status replies) so both deliver identically.
     */
    public void pushToOtherParticipant(ChatMessageDto dto, UUID actingUserId) {
        UUID recipient = dto.senderId().equals(actingUserId) ? dto.receiverId() : dto.senderId();
        if (!sessionRegistry.isOnline(recipient)) {
            // Offline: a closed-app notification, if Web Push is configured. It never blocks or fails the send.
            if (webPush != null && dto.senderId().equals(actingUserId)) {
                try { webPush.notifyNewMessage(recipient, actingUserId, dto.attachmentUrl() == null ? dto.content() : null); }
                catch (RuntimeException ignored) { /* notifications are best-effort */ }
            }
            return;
        }
        markDelivered(dto.id());
        if (dto.senderId().equals(actingUserId)) {
            Map<String, Object> receipt = new HashMap<>();
            receipt.put("type", "delivered");
            receipt.put("conversationWith", recipient.toString());
            receipt.put("messageIds", List.of(dto.id().toString()));
            receipt.put("deliveredAt", Instant.now().toString());
            sessionRegistry.send(actingUserId, receipt);
        }
        Map<String, Object> frame = new HashMap<>();
        frame.put("type", "chat");
        frame.put("id", dto.id().toString());
        frame.put("senderId", dto.senderId().toString());
        frame.put("receiverId", dto.receiverId().toString());
        frame.put("content", dto.content());
        frame.put("attachmentUrl", dto.attachmentUrl() == null ? "" : dto.attachmentUrl());
        frame.put("sentAt", dto.sentAt().toString());
        if (dto.replyTo() != null) frame.put("replyTo", dto.replyTo());
        if (dto.replyToStatusId() != null) {
            frame.put("replyToStatusId", dto.replyToStatusId().toString());
            if (dto.replyToStatus() != null) frame.put("replyToStatus", dto.replyToStatus());
        }
        sessionRegistry.send(recipient, frame);
    }

    @Transactional
    public void markConversationRead(UUID viewerId, UUID friendId) {
        if (!friendService.areFriends(viewerId, friendId)) {
            throw new ForbiddenActionException("You can only read chats with users you are friends with");
        }
        List<UUID> unreadIds = chatMessageRepository.findUnreadMessageIds(viewerId, friendId);
        if (unreadIds.isEmpty()) return;

        Instant now = Instant.now();
        chatMessageRepository.markReadByIds(unreadIds, now);

        // Let the sender's own UI flip their sent-ticks to "read" in realtime.
        if (sessionRegistry.isOnline(friendId)) {
            Map<String, Object> frame = new HashMap<>();
            frame.put("type", "read");
            frame.put("conversationWith", viewerId.toString());
            frame.put("messageIds", unreadIds.stream().map(UUID::toString).toList());
            frame.put("readAt", now.toString());
            sessionRegistry.send(friendId, frame);
        }
    }

    /**
     * Builds the chat-list payload with the newest persisted message for every friend.
     * Friendships that have never exchanged a message are kept at the bottom.
     */
    public List<ChatListItemDto> getChatList(UUID currentUserId) {
        List<FriendRequestDto> friends = friendService.listFriends(currentUserId);
        if (friends.isEmpty()) return List.of();

        List<UUID> friendIds = friends.stream()
                .map(f -> f.otherUser().id())
                .toList();

        Map<UUID, ChatMessage> latestByFriend = chatMessageRepository
                .findLatestMessagesForFriends(currentUserId, friendIds)
                .stream()
                .collect(Collectors.toMap(
                        m -> m.getSenderId().equals(currentUserId) ? m.getReceiverId() : m.getSenderId(),
                        Function.identity()
                ));

        Map<UUID, Long> unreadByFriend = chatMessageRepository.countUnreadPerFriend(currentUserId, friendIds).stream()
                .collect(Collectors.toMap(ChatMessageRepository.UnreadCount::getSenderId, ChatMessageRepository.UnreadCount::getCount));

        return friends.stream()
                .map(friend -> {
                    UUID friendId = friend.otherUser().id();
                    ChatMessage latest = latestByFriend.get(friendId);
                    long unread = unreadByFriend.getOrDefault(friendId, 0L);
                    if (latest == null) {
                        return new ChatListItemDto(friend.otherUser(), null, null, null, null, false, unread);
                    }
                    boolean deleted = latest.isDeleted();
                    return new ChatListItemDto(
                            friend.otherUser(),
                            deleted ? DELETED_PLACEHOLDER : latest.getContent(),
                            deleted ? null : latest.getAttachmentUrl(),
                            latest.getSentAt(),
                            latest.getSenderId(),
                            !deleted && latest.getReplyToMessageId() != null,
                            unread
                    );
                })
                .sorted((a, b) -> {
                    if (a.latestMessageAt() == null && b.latestMessageAt() == null) return 0;
                    if (a.latestMessageAt() == null) return 1;
                    if (b.latestMessageAt() == null) return -1;
                    return b.latestMessageAt().compareTo(a.latestMessageAt());
                })
                .toList();
    }

    public List<ChatMessageDto> getConversation(UUID userA, UUID userB, int page, int size) {
        if (!friendService.areFriends(userA, userB)) {
            throw new ForbiddenActionException("You can only view chats with users you are friends with");
        }
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 100);
        List<ChatMessage> messages = chatMessageRepository
                .findConversation(userA, userB, PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "sentAt")))
                .getContent();

        return hydrate(messages, userA);
    }

    /** Batch-hydrates a page of messages with reply previews and reaction summaries in O(1) extra queries. */
    private List<ChatMessageDto> hydrate(List<ChatMessage> messages, UUID viewerId) {
        if (messages.isEmpty()) return List.of();

        List<UUID> replyIds = messages.stream()
                .map(ChatMessage::getReplyToMessageId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<UUID, ChatMessage> replyTargets = replyIds.isEmpty() ? Map.of()
                : chatMessageRepository.findAllByIdIn(replyIds).stream()
                        .collect(Collectors.toMap(ChatMessage::getId, Function.identity()));

        List<UUID> messageIds = messages.stream().map(ChatMessage::getId).toList();
        Map<UUID, List<MessageReaction>> reactionsByMessage = messageReactionRepository
                .findByMessageIdIn(messageIds).stream()
                .collect(Collectors.groupingBy(MessageReaction::getMessageId));

        return messages.stream()
                .map(m -> toDto(m,
                        m.getReplyToMessageId() != null ? replyTargets.get(m.getReplyToMessageId()) : null,
                        reactionsByMessage.getOrDefault(m.getId(), List.of()),
                        viewerId))
                .toList();
    }

    @Transactional
    public ChatMessageDto addReaction(UUID userId, UUID messageId, String reactionType) {
        if (!isPlausibleEmoji(reactionType)) {
            throw new IllegalArgumentException("Unsupported reaction type");
        }
        ChatMessage message = requireParticipant(userId, messageId);
        if (message.isDeleted()) {
            throw new ForbiddenActionException("Cannot react to a deleted message");
        }

        MessageReaction reaction = messageReactionRepository.findByMessageIdAndUserId(messageId, userId)
                .orElseGet(() -> MessageReaction.builder().messageId(messageId).userId(userId).build());
        reaction.setReactionType(reactionType);
        messageReactionRepository.save(reaction);

        ChatMessageDto dto = toDtoWithFreshState(message, userId);
        notifyReactionChange(message, userId, dto);
        return dto;
    }

    @Transactional
    public ChatMessageDto removeReaction(UUID userId, UUID messageId) {
        ChatMessage message = requireParticipant(userId, messageId);
        messageReactionRepository.deleteByMessageIdAndUserId(messageId, userId);

        ChatMessageDto dto = toDtoWithFreshState(message, userId);
        notifyReactionChange(message, userId, dto);
        return dto;
    }

    @Transactional
    public void hideForMe(UUID userId, UUID messageId) {
        // "Delete for me": no sender/receiver restriction — either participant may hide
        // their own copy. Idempotent, and never touches the message row itself, so it
        // has zero effect on the other participant or on delete-for-everyone.
        requireParticipant(userId, messageId);
        if (messageHiddenForRepository.existsByMessageIdAndUserId(messageId, userId)) return;
        messageHiddenForRepository.save(MessageHiddenFor.builder().messageId(messageId).userId(userId).build());
    }


    /**
     * Called when a user's WebSocket connects: everything sent to them while they were
     * offline becomes "delivered", and each online sender is told so their ticks update.
     */
    @Transactional
    public void markPendingDeliveredOnConnect(UUID userId) {
        List<ChatMessage> pending = chatMessageRepository.findUndeliveredFor(userId);
        if (pending.isEmpty()) return;
        Instant now = Instant.now();
        chatMessageRepository.markDeliveredByIds(pending.stream().map(ChatMessage::getId).toList(), now);
        Map<UUID, List<String>> bySender = pending.stream().collect(Collectors.groupingBy(
                ChatMessage::getSenderId,
                Collectors.mapping(m -> m.getId().toString(), Collectors.toList())));
        bySender.forEach((senderId, ids) -> {
            if (!sessionRegistry.isOnline(senderId)) return;
            Map<String, Object> receipt = new HashMap<>();
            receipt.put("type", "delivered");
            receipt.put("conversationWith", userId.toString());
            receipt.put("messageIds", ids);
            receipt.put("deliveredAt", now.toString());
            sessionRegistry.send(senderId, receipt);
        });
    }

    @Transactional
    public ChatMessageDto editMessage(UUID userId, UUID messageId, String newContent) {
        ChatMessage message = chatMessageRepository.findById(messageId)
                .orElseThrow(() -> new ResourceNotFoundException("Message not found"));
        if (!message.getSenderId().equals(userId)) {
            throw new ForbiddenActionException("You can only edit your own message");
        }
        if (message.isDeleted()) {
            throw new IllegalArgumentException("A deleted message can't be edited");
        }
        UUID otherParty = message.getReceiverId();
        if (!friendService.areFriends(userId, otherParty)) {
            throw new ForbiddenActionException("You can only edit messages in an active conversation");
        }
        String safe = newContent == null ? "" : newContent.trim();
        if (safe.isEmpty()) throw new IllegalArgumentException("Message cannot be empty");
        if (safe.length() > 5000) throw new IllegalArgumentException("Message is too long");
        if (Instant.now().isAfter(message.getSentAt().plus(Duration.ofMinutes(editWindowMinutes)))) {
            throw new ForbiddenActionException("Messages can only be edited for " + editWindowMinutes + " minutes after sending");
        }
        message.setContent(safe);
        message.setEditedAt(Instant.now());
        chatMessageRepository.save(message);

        ChatMessageDto dto = toDtoWithFreshState(message, userId);
        if (sessionRegistry.isOnline(otherParty)) {
            Map<String, Object> frame = new HashMap<>();
            frame.put("type", "message_edited");
            frame.put("id", message.getId().toString());
            frame.put("conversationWith", userId.toString());
            frame.put("content", safe);
            frame.put("editedAt", message.getEditedAt().toString());
            sessionRegistry.send(otherParty, frame);
        }
        return dto;
    }

    /** Searches the caller's own messages. Optionally limited to one conversation. */
    @Transactional(readOnly = true)
    public List<MessageSearchResultDto> searchMessages(UUID userId, String query, UUID friendId) {
        String term = query == null ? "" : query.trim();
        if (term.length() < 2) throw new IllegalArgumentException("Type at least 2 characters to search");
        if (term.length() > 100) throw new IllegalArgumentException("Search text is too long");
        // Escape LIKE wildcards so user input is matched literally (escape char is '!').
        String escaped = term.toLowerCase().replace("!", "!!").replace("%", "!%").replace("_", "!_");
        String pattern = "%" + escaped + "%";

        List<ChatMessage> hits;
        if (friendId != null) {
            if (!friendService.areFriends(userId, friendId)) {
                throw new ForbiddenActionException("You can only search conversations with your friends");
            }
            hits = chatMessageRepository.searchInConversation(userId, friendId, pattern, PageRequest.of(0, 50));
        } else {
            hits = chatMessageRepository.searchAll(userId, pattern, PageRequest.of(0, 50));
        }
        if (hits.isEmpty()) return List.of();

        Map<UUID, Boolean> friendCache = new HashMap<>();
        Map<UUID, User> userCache = new HashMap<>();
        List<ChatMessage> visible = new ArrayList<>();
        for (ChatMessage m : hits) {
            UUID other = m.getSenderId().equals(userId) ? m.getReceiverId() : m.getSenderId();
            boolean ok = friendCache.computeIfAbsent(other, o -> friendService.areFriends(userId, o));
            if (ok) visible.add(m);
        }
        List<ChatMessageDto> dtos = hydrate(visible, userId);
        List<MessageSearchResultDto> results = new ArrayList<>();
        for (int i = 0; i < visible.size(); i++) {
            ChatMessage m = visible.get(i);
            UUID other = m.getSenderId().equals(userId) ? m.getReceiverId() : m.getSenderId();
            User u = userCache.computeIfAbsent(other, id -> userRepository.findById(id).orElse(null));
            if (u == null) continue;
            results.add(new MessageSearchResultDto(dtos.get(i), new UserSummaryDto(
                    u.getId(), u.isDeleted() ? "Deleted User" : u.getUsername(), u.getPublicId(),
                    u.getProfilePictureUrl(), u.isDeleted())));
        }
        return results;
    }

    @Transactional
    public ChatMessageDto deleteMessage(UUID userId, UUID messageId) {
        ChatMessage message = chatMessageRepository.findById(messageId)
                .orElseThrow(() -> new ResourceNotFoundException("Message not found"));
        if (!message.getSenderId().equals(userId)) {
            throw new ForbiddenActionException("You can only delete your own message");
        }
        if (!message.isDeleted()) {
            message.setDeletedAt(Instant.now());
            message.setDeletedBy(userId);
            chatMessageRepository.save(message);
            if (message.getAttachmentUrl() != null && !message.getAttachmentUrl().isBlank()) {
                removeFileAfterCommit(message.getAttachmentUrl());
            }
        }

        ChatMessageDto dto = toDtoWithFreshState(message, userId);
        UUID otherParty = message.getReceiverId().equals(userId) ? message.getSenderId() : message.getReceiverId();
        if (sessionRegistry.isOnline(otherParty)) {
            sessionRegistry.send(otherParty, Map.of(
                    "type", "message_deleted",
                    "id", message.getId().toString(),
                    "conversationWith", userId.toString()
            ));
        }
        return dto;
    }

    /** "Delete for everyone" must also remove the uploaded file from public storage, not just hide the message. */
    private void removeFileAfterCommit(String url) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { storageService.delete(url); }
                    });
        } else {
            storageService.delete(url);
        }
    }

    private void notifyReactionChange(ChatMessage message, UUID actingUserId, ChatMessageDto dto) {
        UUID otherParty = message.getReceiverId().equals(actingUserId) ? message.getSenderId() : message.getReceiverId();
        if (!sessionRegistry.isOnline(otherParty)) return;
        Map<String, Object> frame = new HashMap<>();
        frame.put("type", "reaction");
        frame.put("messageId", message.getId().toString());
        frame.put("reactions", dto.reactions());
        sessionRegistry.send(otherParty, frame);
    }

    private boolean isPlausibleEmoji(String value) {
        if (value == null || value.isBlank() || value.length() > 32) return false;
        return !PLAIN_TEXT_PATTERN.matcher(value).matches();
    }

    /** Confirms the user is either the sender or receiver of the message (never trusts the client's word for it). */
    private ChatMessage requireParticipant(UUID userId, UUID messageId) {
        ChatMessage message = chatMessageRepository.findById(messageId)
                .orElseThrow(() -> new ResourceNotFoundException("Message not found"));
        if (!message.getSenderId().equals(userId) && !message.getReceiverId().equals(userId)) {
            throw new ForbiddenActionException("You do not have access to this message");
        }
        return message;
    }

    private ChatMessageDto toDtoWithFreshState(ChatMessage message, UUID viewerId) {
        ChatMessage replyTarget = message.getReplyToMessageId() != null
                ? chatMessageRepository.findById(message.getReplyToMessageId()).orElse(null)
                : null;
        List<MessageReaction> reactions = messageReactionRepository.findByMessageId(message.getId());
        return toDto(message, replyTarget, reactions, viewerId);
    }

    private ChatMessageDto toDto(ChatMessage m, ChatMessage replyTarget, List<MessageReaction> reactions, UUID viewerId) {
        boolean deleted = m.isDeleted();

        ReplyPreviewDto replyPreview = null;
        if (m.getReplyToMessageId() != null) {
            if (replyTarget == null) {
                replyPreview = new ReplyPreviewDto(m.getReplyToMessageId(), null, null, null, true);
            } else if (replyTarget.isDeleted()) {
                replyPreview = new ReplyPreviewDto(replyTarget.getId(), replyTarget.getSenderId(), null, null, true);
            } else {
                String snippet = replyTarget.getContent() == null ? "" : replyTarget.getContent();
                if (snippet.length() > REPLY_SNIPPET_MAX) snippet = snippet.substring(0, REPLY_SNIPPET_MAX) + "…";
                replyPreview = new ReplyPreviewDto(
                        replyTarget.getId(), replyTarget.getSenderId(), snippet,
                        replyTarget.getAttachmentUrl(), false);
            }
        }

        StatusReplyPreviewDto statusReplyPreview = null;
        if (m.getReplyToStatusId() != null) {
            var status = statusPostRepository.findById(m.getReplyToStatusId()).orElse(null);
            if (status != null) {
                String authorName = userRepository.findById(status.getUserId())
                        .map(user -> user.isDeleted() ? "Deleted User" : user.getUsername())
                        .orElse("Status");
                statusReplyPreview = new StatusReplyPreviewDto(
                        status.getId(), status.getUserId(), authorName, status.getMediaUrl(),
                        status.getTextContent(), status.getCaption(), status.getBackgroundColor());
            }
        }
        List<ReactionSummaryDto> reactionSummaries = reactions.stream()
                .collect(Collectors.groupingBy(MessageReaction::getReactionType))
                .entrySet().stream()
                .map(e -> new ReactionSummaryDto(
                        e.getKey(),
                        e.getValue().size(),
                        e.getValue().stream().anyMatch(r -> r.getUserId().equals(viewerId))))
                .sorted(Comparator.comparing(ReactionSummaryDto::reactionType))
                .toList();

        return new ChatMessageDto(
                m.getId(), m.getSenderId(), m.getReceiverId(),
                deleted ? DELETED_PLACEHOLDER : m.getContent(),
                deleted ? null : m.getAttachmentUrl(),
                m.getSentAt(), m.getDeliveredAt(), m.getReadAt(),
                replyPreview, m.getReplyToStatusId(), statusReplyPreview,
                new ArrayList<>(reactionSummaries),
                deleted,
                m.getEditedAt()
        );
    }
}
