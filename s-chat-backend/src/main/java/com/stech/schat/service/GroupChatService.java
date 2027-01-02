package com.stech.schat.service;

import com.stech.schat.dto.*;
import com.stech.schat.exception.ForbiddenActionException;
import com.stech.schat.exception.ResourceNotFoundException;
import com.stech.schat.model.*;
import com.stech.schat.repository.*;
import com.stech.schat.websocket.WebSocketSessionRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class GroupChatService {
    private static final int MAX_MEMBERS = 50;
    private static final String DELETED_TEXT = "This message was deleted";
    private static final Set<String> REACTIONS = Set.of("\u2764\uFE0F", "😂", "👍", "😮", "😢", "🙏", "🔥", "👏", "🎉");
    private static final Pattern MENTION = Pattern.compile("(?<![A-Za-z0-9_.])@([A-Za-z0-9_.]{2,32})");

    public record Reader(UUID userId, String username, Instant readAt) {}
    public record Readers(List<Reader> readBy, List<Reader> notReadBy) {}
    /** Everything needed to turn messages into DTOs with a handful of queries instead of one per message. */
    private record Ctx(Map<UUID, User> users, List<ChatGroupMember> members,
                       Map<UUID, List<GroupMessageReaction>> reactions, Map<UUID, ChatGroupMessage> replyTargets) {}

    private final ChatGroupRepository groupRepository;
    private final ChatGroupMemberRepository memberRepository;
    private final ChatGroupMessageRepository messageRepository;
    private final GroupMessageReactionRepository reactionRepository;
    private final UserRepository userRepository;
    private final FriendService friendService;
    private final StorageService storageService;
    private final WebSocketSessionRegistry sessionRegistry;
    private final long editWindowMinutes;

    // Field-injected and optional: with Web Push unconfigured, offline members simply aren't pinged.
    @Autowired(required = false)
    private WebPushService webPush;

    public GroupChatService(ChatGroupRepository groupRepository,
                            ChatGroupMemberRepository memberRepository,
                            ChatGroupMessageRepository messageRepository,
                            GroupMessageReactionRepository reactionRepository,
                            UserRepository userRepository,
                            FriendService friendService,
                            StorageService storageService,
                            WebSocketSessionRegistry sessionRegistry,
                            @Value("${app.chat.edit-window-minutes:15}") long editWindowMinutes) {
        this.groupRepository = groupRepository;
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.reactionRepository = reactionRepository;
        this.userRepository = userRepository;
        this.friendService = friendService;
        this.storageService = storageService;
        this.sessionRegistry = sessionRegistry;
        this.editWindowMinutes = editWindowMinutes;
    }

    // ================================================================= groups
    @Transactional
    public GroupDetailsDto create(UUID creatorId, CreateGroupRequest request) {
        activeUser(creatorId);
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isBlank()) throw new IllegalArgumentException("Group name is required");
        if (name.length() > 80) throw new IllegalArgumentException("Group name is too long");

        LinkedHashSet<UUID> ids = new LinkedHashSet<>();
        if (request.memberIds() != null) ids.addAll(request.memberIds());
        ids.remove(creatorId);
        if (ids.size() > MAX_MEMBERS - 1) throw new IllegalArgumentException("A group can have at most 50 members");

        for (UUID id : ids) {
            activeUser(id);
            if (!friendService.areFriends(creatorId, id)) {
                throw new ForbiddenActionException("You can only add your friends to a group");
            }
        }

        String avatar = request.avatarUrl();
        if (avatar != null && !avatar.isBlank()) {
            if (avatar.length() > 512 || !storageService.isManagedUrl(avatar)) {
                throw new IllegalArgumentException("Invalid group image");
            }
        } else avatar = null;

        ChatGroup group = groupRepository.save(ChatGroup.builder()
                .name(name)
                .avatarUrl(avatar)
                .createdBy(creatorId)
                .build());

        memberRepository.save(ChatGroupMember.builder()
                .groupId(group.getId()).userId(creatorId)
                .role(ChatGroupMember.MemberRole.ADMIN).build());
        for (UUID id : ids) {
            memberRepository.save(ChatGroupMember.builder()
                    .groupId(group.getId()).userId(id)
                    .role(ChatGroupMember.MemberRole.MEMBER).build());
        }

        broadcastGroupEvent(group.getId(), Map.of("type", "group_created", "groupId", group.getId().toString()));
        return details(creatorId, group.getId());
    }

    @Transactional(readOnly = true)
    public List<GroupSummaryDto> list(UUID userId) {
        List<GroupSummaryDto> out = new ArrayList<>();
        for (ChatGroupMember m : memberRepository.findByUserIdOrderByJoinedAtDesc(userId)) {
            ChatGroup g = groupRepository.findById(m.getGroupId()).orElse(null);
            if (g == null) continue;
            ChatGroupMessage last = messageRepository.findFirstByGroupIdOrderBySentAtDesc(g.getId()).orElse(null);
            Instant since = m.getLastReadAt() != null ? m.getLastReadAt() : m.getJoinedAt();
            long unread = messageRepository.countUnread(g.getId(), since, userId);
            String senderName = null;
            if (last != null) senderName = nameOf(userRepository.findById(last.getSenderId()).orElse(null));
            out.add(new GroupSummaryDto(g.getId(), g.getName(), g.getAvatarUrl(), g.getCreatedBy(), g.getCreatedAt(),
                    m.getRole().name(), (int) memberRepository.countByGroupId(g.getId()),
                    last == null ? null : (last.isDeleted() ? DELETED_TEXT : last.getContent()),
                    last == null || last.isDeleted() ? null : last.getAttachmentUrl(),
                    last == null ? null : last.getSentAt(), last == null ? null : last.getSenderId(), senderName, unread));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public GroupDetailsDto details(UUID userId, UUID groupId) {
        ChatGroup group = requireGroup(groupId);
        ChatGroupMember me = requireMember(groupId, userId);
        List<ChatGroupMember> members = memberRepository.findByGroupIdOrderByJoinedAtAsc(groupId);
        List<UUID> ids = members.stream().map(ChatGroupMember::getUserId).toList();
        Map<UUID, User> users = new HashMap<>();
        userRepository.findAllById(ids).forEach(u -> users.put(u.getId(), u));

        List<GroupMemberDto> dto = members.stream().map(m -> {
            User u = users.get(m.getUserId());
            return new GroupMemberDto(m.getUserId(), u == null || u.isDeleted() ? "Deleted User" : u.getUsername(),
                    u == null ? "" : u.getPublicId(), u == null ? null : u.getProfilePictureUrl(),
                    m.getRole().name(), m.getJoinedAt());
        }).toList();
        return new GroupDetailsDto(group.getId(), group.getName(), group.getAvatarUrl(), group.getCreatedBy(),
                group.getCreatedAt(), me.getRole().name(), dto);
    }

    @Transactional
    public GroupDetailsDto updateGroup(UUID actorId, UUID groupId, String name, String avatarUrl) {
        ChatGroup group = requireGroup(groupId);
        requireAdmin(groupId, actorId);
        if (name != null) {
            String n = name.trim();
            if (n.isBlank()) throw new IllegalArgumentException("Group name is required");
            if (n.length() > 80) throw new IllegalArgumentException("Group name is too long");
            group.setName(n);
        }
        if (avatarUrl != null) { // "" removes the picture, null leaves it alone
            if (avatarUrl.isBlank()) group.setAvatarUrl(null);
            else if (avatarUrl.length() > 512 || !storageService.isManagedUrl(avatarUrl)) throw new IllegalArgumentException("Invalid group image");
            else group.setAvatarUrl(avatarUrl);
        }
        groupRepository.save(group);
        Map<String, Object> frame = new HashMap<>();
        frame.put("type", "group_updated");
        frame.put("groupId", groupId.toString());
        frame.put("name", group.getName());
        frame.put("avatarUrl", group.getAvatarUrl() == null ? "" : group.getAvatarUrl());
        broadcastGroupEvent(groupId, frame);
        return details(actorId, groupId);
    }

    // ================================================================= messages
    @Transactional(readOnly = true)
    public List<GroupMessageDto> history(UUID userId, UUID groupId, int page, int size) {
        requireMember(groupId, userId);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        List<ChatGroupMessage> messages = new ArrayList<>(messageRepository.findByGroupIdOrderBySentAtDesc(
                groupId, PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "sentAt"))).getContent());
        Collections.reverse(messages);
        Ctx ctx = context(groupId, messages);
        return messages.stream().map(m -> toDto(m, ctx, userId, null)).toList();
    }

    @Transactional(readOnly = true)
    public Optional<UUID> findIdByClientMessageId(UUID senderId, String clientMessageId) {
        if (clientMessageId == null || clientMessageId.isBlank()) return Optional.empty();
        return messageRepository.findBySenderIdAndClientMsgId(senderId, clientMessageId).map(ChatGroupMessage::getId);
    }

    @Transactional
    public GroupMessageDto sendMessage(UUID senderId, UUID groupId, String content, String attachmentUrl) {
        return sendMessage(senderId, groupId, content, attachmentUrl, null, null);
    }

    @Transactional
    public GroupMessageDto sendMessage(UUID senderId, UUID groupId, String content, String attachmentUrl,
                                       UUID replyToMessageId, String clientMessageId) {
        ChatGroup group = requireGroup(groupId);
        requireMember(groupId, senderId);
        String safe = content == null ? "" : content.trim();
        if (safe.length() > 5000) throw new IllegalArgumentException("Message is too long");
        if (attachmentUrl != null && attachmentUrl.isBlank()) attachmentUrl = null;
        if (attachmentUrl != null && (attachmentUrl.length() > 512 || !storageService.isManagedUrl(attachmentUrl))) {
            throw new IllegalArgumentException("Invalid attachment");
        }
        if (safe.isBlank() && attachmentUrl == null) throw new IllegalArgumentException("Message cannot be empty");
        if (replyToMessageId != null) {
            ChatGroupMessage target = messageRepository.findById(replyToMessageId).orElse(null);
            if (target == null || !target.getGroupId().equals(groupId)) throw new IllegalArgumentException("The message you're replying to isn't in this group");
        }
        String clientId = clientMessageId != null && clientMessageId.matches("[A-Za-z0-9_-]{1,64}") ? clientMessageId : null;

        ChatGroupMessage message = messageRepository.save(ChatGroupMessage.builder()
                .groupId(groupId).senderId(senderId).content(safe).attachmentUrl(attachmentUrl)
                .replyToMessageId(replyToMessageId).clientMsgId(clientId).build());
        memberRepository.markRead(groupId, senderId, message.getSentAt()); // writing implies having read everything before it

        Ctx ctx = context(groupId, List.of(message));
        GroupMessageDto dto = toDto(message, ctx, senderId, clientId);
        deliver(group, message, dto, ctx);
        return dto;
    }

    @Transactional
    public GroupMessageDto editMessage(UUID userId, UUID groupId, UUID messageId, String newContent) {
        requireMember(groupId, userId);
        ChatGroupMessage m = requireMessage(groupId, messageId);
        if (!m.getSenderId().equals(userId)) throw new ForbiddenActionException("You can only edit your own messages");
        if (m.isDeleted()) throw new IllegalArgumentException("This message was deleted");
        String safe = newContent == null ? "" : newContent.trim();
        if (safe.isBlank()) throw new IllegalArgumentException("Message cannot be empty");
        if (safe.length() > 5000) throw new IllegalArgumentException("Message is too long");
        if (Instant.now().isAfter(m.getSentAt().plus(Duration.ofMinutes(editWindowMinutes)))) {
            throw new ForbiddenActionException("Messages can only be edited for " + editWindowMinutes + " minutes after sending");
        }
        m.setContent(safe);
        m.setEditedAt(Instant.now());
        messageRepository.save(m);
        GroupMessageDto dto = toDto(m, context(groupId, List.of(m)), userId, null);
        Map<String, Object> frame = new HashMap<>();
        frame.put("type", "group_message_edited");
        frame.put("groupId", groupId.toString());
        frame.put("id", messageId.toString());
        frame.put("content", safe);
        frame.put("editedAt", m.getEditedAt().toString());
        frame.put("mentions", dto.mentions().stream().map(UUID::toString).toList());
        broadcastGroupEvent(groupId, frame);
        return dto;
    }

    /** The sender, or a group admin, may delete. The uploaded file is removed too, not just hidden. */
    @Transactional
    public GroupMessageDto deleteMessage(UUID userId, UUID groupId, UUID messageId) {
        ChatGroupMember me = requireMember(groupId, userId);
        ChatGroupMessage m = requireMessage(groupId, messageId);
        if (!m.getSenderId().equals(userId) && me.getRole() != ChatGroupMember.MemberRole.ADMIN) {
            throw new ForbiddenActionException("Only the sender or a group admin can delete this message");
        }
        if (!m.isDeleted()) {
            String file = m.getAttachmentUrl();
            m.setDeletedAt(Instant.now());
            m.setDeletedBy(userId);
            messageRepository.save(m);
            if (file != null && !file.isBlank()) removeFileAfterCommit(file);
            Map<String, Object> frame = new HashMap<>();
            frame.put("type", "group_message_deleted");
            frame.put("groupId", groupId.toString());
            frame.put("id", messageId.toString());
            frame.put("deletedBy", userId.toString());
            broadcastGroupEvent(groupId, frame);
        }
        return toDto(m, context(groupId, List.of(m)), userId, null);
    }

    @Transactional
    public List<GroupMessageDto.Reaction> react(UUID userId, UUID groupId, UUID messageId, String type) {
        requireMember(groupId, userId);
        ChatGroupMessage m = requireMessage(groupId, messageId);
        if (m.isDeleted()) throw new IllegalArgumentException("This message was deleted");
        if (type == null || !REACTIONS.contains(type)) throw new IllegalArgumentException("Unsupported reaction");
        GroupMessageReaction r = reactionRepository.findById(new GroupMessageReaction.Key(messageId, userId))
                .orElseGet(() -> GroupMessageReaction.builder().messageId(messageId).userId(userId).build());
        r.setReactionType(type);
        r.setCreatedAt(Instant.now());
        reactionRepository.save(r);
        return broadcastReactions(groupId, messageId);
    }

    @Transactional
    public List<GroupMessageDto.Reaction> unreact(UUID userId, UUID groupId, UUID messageId) {
        requireMember(groupId, userId);
        requireMessage(groupId, messageId);
        GroupMessageReaction.Key key = new GroupMessageReaction.Key(messageId, userId);
        if (reactionRepository.existsById(key)) reactionRepository.deleteById(key);
        return broadcastReactions(groupId, messageId);
    }

    @Transactional
    public void markRead(UUID userId, UUID groupId) {
        requireMember(groupId, userId);
        Instant now = Instant.now();
        memberRepository.markRead(groupId, userId, now);
        Map<String, Object> frame = new HashMap<>();
        frame.put("type", "group_read");
        frame.put("groupId", groupId.toString());
        frame.put("userId", userId.toString());
        frame.put("readAt", now.toString());
        for (ChatGroupMember member : memberRepository.findByGroupIdOrderByJoinedAtAsc(groupId)) {
            if (!member.getUserId().equals(userId) && sessionRegistry.isOnline(member.getUserId())) sessionRegistry.send(member.getUserId(), frame);
        }
    }

    /** "Message info": who has read it. Only the sender can see this. */
    @Transactional(readOnly = true)
    public Readers readers(UUID userId, UUID groupId, UUID messageId) {
        requireMember(groupId, userId);
        ChatGroupMessage m = requireMessage(groupId, messageId);
        if (!m.getSenderId().equals(userId)) throw new ForbiddenActionException("Only the sender can see who read a message");
        List<ChatGroupMember> members = memberRepository.findByGroupIdOrderByJoinedAtAsc(groupId);
        Map<UUID, User> users = new HashMap<>();
        userRepository.findAllById(members.stream().map(ChatGroupMember::getUserId).toList()).forEach(u -> users.put(u.getId(), u));
        List<Reader> read = new ArrayList<>(), unread = new ArrayList<>();
        for (ChatGroupMember mem : members) {
            if (mem.getUserId().equals(userId)) continue;
            boolean seen = mem.getLastReadAt() != null && !mem.getLastReadAt().isBefore(m.getSentAt());
            (seen ? read : unread).add(new Reader(mem.getUserId(), nameOf(users.get(mem.getUserId())), seen ? mem.getLastReadAt() : null));
        }
        return new Readers(read, unread);
    }

    public void relayTyping(UUID senderId, UUID groupId, boolean typing) {
        if (!memberRepository.existsByGroupIdAndUserId(groupId, senderId)) return;
        String name = nameOf(userRepository.findById(senderId).orElse(null));
        Map<String, Object> frame = new HashMap<>();
        frame.put("type", "group_typing");
        frame.put("groupId", groupId.toString());
        frame.put("from", senderId.toString());
        frame.put("fromName", name);
        frame.put("isTyping", typing);
        for (ChatGroupMember member : memberRepository.findByGroupIdOrderByJoinedAtAsc(groupId)) {
            if (!member.getUserId().equals(senderId) && sessionRegistry.isOnline(member.getUserId())) sessionRegistry.send(member.getUserId(), frame);
        }
    }

    // ================================================================= members
    @Transactional
    public void addMember(UUID actorId, UUID groupId, UUID userId) {
        requireAdmin(groupId, actorId);
        activeUser(userId);
        if (!friendService.areFriends(actorId, userId)) {
            throw new ForbiddenActionException("You can only add your friends to a group");
        }
        if (memberRepository.existsByGroupIdAndUserId(groupId, userId)) return;
        if (memberRepository.countByGroupId(groupId) >= MAX_MEMBERS) {
            throw new IllegalArgumentException("A group can have at most 50 members");
        }
        memberRepository.save(ChatGroupMember.builder().groupId(groupId).userId(userId).role(ChatGroupMember.MemberRole.MEMBER).build());
        notifyMembership(groupId, "group_member_added", userId);
    }

    @Transactional
    public void removeMember(UUID actorId, UUID groupId, UUID userId) {
        ChatGroup group = requireGroup(groupId);
        requireAdmin(groupId, actorId);
        ChatGroupMember target = requireMember(groupId, userId);
        if (userId.equals(group.getCreatedBy())) throw new ForbiddenActionException("The group creator cannot be removed");
        if (userId.equals(actorId)) throw new ForbiddenActionException("Use Leave group to leave the group");
        memberRepository.delete(target);
        notifyMembership(groupId, "group_member_removed", userId);
    }

    @Transactional
    public void promote(UUID actorId, UUID groupId, UUID userId) {
        ChatGroup group = requireGroup(groupId);
        requireAdmin(groupId, actorId);
        ChatGroupMember target = requireMember(groupId, userId);
        if (userId.equals(group.getCreatedBy())) return;
        target.setRole(ChatGroupMember.MemberRole.ADMIN);
        memberRepository.save(target);
        notifyMembership(groupId, "group_admin_promoted", userId);
    }

    @Transactional
    public void demote(UUID actorId, UUID groupId, UUID userId) {
        ChatGroup group = requireGroup(groupId);
        requireAdmin(groupId, actorId);
        ChatGroupMember target = requireMember(groupId, userId);
        if (userId.equals(group.getCreatedBy())) throw new ForbiddenActionException("The group creator must remain an admin");
        target.setRole(ChatGroupMember.MemberRole.MEMBER);
        memberRepository.save(target);
        notifyMembership(groupId, "group_admin_demoted", userId);
    }

    @Transactional
    public void transferOwnership(UUID actorId, UUID groupId, UUID newOwnerId) {
        ChatGroup group = requireGroup(groupId);
        if (!actorId.equals(group.getCreatedBy())) {
            throw new ForbiddenActionException("Only the group creator can transfer ownership");
        }
        if (actorId.equals(newOwnerId)) return;

        ChatGroupMember target = requireMember(groupId, newOwnerId);
        target.setRole(ChatGroupMember.MemberRole.ADMIN);
        memberRepository.save(target);

        group.setCreatedBy(newOwnerId);
        groupRepository.save(group);

        Map<String, Object> frame = new HashMap<>();
        frame.put("type", "group_ownership_transferred");
        frame.put("groupId", groupId.toString());
        frame.put("userId", newOwnerId.toString());
        broadcastGroupEvent(groupId, frame);
    }

    @Transactional
    public void leave(UUID userId, UUID groupId) {
        ChatGroup group = requireGroup(groupId);
        ChatGroupMember me = requireMember(groupId, userId);
        if (userId.equals(group.getCreatedBy())) throw new ForbiddenActionException("The group creator cannot leave; transfer admin ownership first");
        memberRepository.delete(me);
        notifyMembership(groupId, "group_member_left", userId);
    }

    // ================================================================= helpers
    private ChatGroup requireGroup(UUID groupId) {
        return groupRepository.findById(groupId).orElseThrow(() -> new ResourceNotFoundException("Group not found"));
    }

    private ChatGroupMember requireMember(UUID groupId, UUID userId) {
        return memberRepository.findByGroupIdAndUserId(groupId, userId)
                .orElseThrow(() -> new ForbiddenActionException("You are not a member of this group"));
    }

    private ChatGroupMember requireAdmin(UUID groupId, UUID userId) {
        ChatGroupMember member = requireMember(groupId, userId);
        if (member.getRole() != ChatGroupMember.MemberRole.ADMIN) {
            throw new ForbiddenActionException("Only group admins can manage members");
        }
        return member;
    }

    private ChatGroupMessage requireMessage(UUID groupId, UUID messageId) {
        ChatGroupMessage m = messageRepository.findById(messageId).orElseThrow(() -> new ResourceNotFoundException("Message not found"));
        if (!m.getGroupId().equals(groupId)) throw new ResourceNotFoundException("Message not found");
        return m;
    }

    private User activeUser(UUID id) {
        User u = userRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (u.isDeleted()) throw new ResourceNotFoundException("User not found");
        return u;
    }

    private static String nameOf(User u) { return u == null || u.isDeleted() ? "Deleted User" : u.getUsername(); }

    private static String snippet(String s) {
        if (s == null) return null;
        String t = s.strip();
        return t.length() > 120 ? t.substring(0, 120) : t;
    }

    private Ctx context(UUID groupId, List<ChatGroupMessage> msgs) {
        List<ChatGroupMember> members = memberRepository.findByGroupIdOrderByJoinedAtAsc(groupId);
        Set<UUID> replyIds = msgs.stream().map(ChatGroupMessage::getReplyToMessageId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, ChatGroupMessage> targets = new HashMap<>();
        if (!replyIds.isEmpty()) {
            messageRepository.findAllById(replyIds).stream().filter(t -> t.getGroupId().equals(groupId)).forEach(t -> targets.put(t.getId(), t));
        }
        Set<UUID> userIds = new HashSet<>();
        members.forEach(m -> userIds.add(m.getUserId()));
        msgs.forEach(m -> userIds.add(m.getSenderId()));
        targets.values().forEach(t -> userIds.add(t.getSenderId()));
        Map<UUID, User> users = new HashMap<>();
        userRepository.findAllById(userIds).forEach(u -> users.put(u.getId(), u));
        Map<UUID, List<GroupMessageReaction>> reactions = msgs.isEmpty() ? Map.of()
                : reactionRepository.findByMessageIdIn(msgs.stream().map(ChatGroupMessage::getId).toList()).stream()
                        .collect(Collectors.groupingBy(GroupMessageReaction::getMessageId));
        return new Ctx(users, members, reactions, targets);
    }

    private GroupMessageDto toDto(ChatGroupMessage m, Ctx c, UUID viewerId, String clientMessageId) {
        User sender = c.users().get(m.getSenderId());
        boolean del = m.isDeleted();
        GroupMessageDto.Reply reply = null;
        if (m.getReplyToMessageId() != null) {
            ChatGroupMessage t = c.replyTargets().get(m.getReplyToMessageId());
            if (t != null) {
                reply = new GroupMessageDto.Reply(t.getId(), t.getSenderId(), nameOf(c.users().get(t.getSenderId())),
                        t.isDeleted() ? null : snippet(t.getContent()), t.isDeleted() ? null : t.getAttachmentUrl(), t.isDeleted());
            }
        }
        List<GroupMessageDto.Reaction> reactions = del ? List.of() : c.reactions().getOrDefault(m.getId(), List.of()).stream()
                .map(r -> new GroupMessageDto.Reaction(r.getUserId(), r.getReactionType())).toList();
        int recipients = Math.max(0, c.members().size() - 1), readBy = 0;
        if (viewerId != null && viewerId.equals(m.getSenderId())) {
            for (ChatGroupMember mem : c.members()) {
                if (!mem.getUserId().equals(m.getSenderId()) && mem.getLastReadAt() != null && !mem.getLastReadAt().isBefore(m.getSentAt())) readBy++;
            }
        }
        return new GroupMessageDto(m.getId(), m.getGroupId(), m.getSenderId(), nameOf(sender),
                sender == null ? null : sender.getProfilePictureUrl(),
                del ? DELETED_TEXT : m.getContent(), del ? null : m.getAttachmentUrl(), m.getSentAt(), del,
                m.getEditedAt(), reply, reactions, del ? List.of() : mentionedIds(m.getContent(), c), readBy, recipients, clientMessageId);
    }

    /** @username tokens that match a current member. */
    private List<UUID> mentionedIds(String content, Ctx c) {
        if (content == null || content.indexOf('@') < 0) return List.of();
        Set<String> names = new HashSet<>();
        Matcher mt = MENTION.matcher(content);
        while (mt.find()) names.add(mt.group(1).toLowerCase());
        if (names.isEmpty()) return List.of();
        List<UUID> out = new ArrayList<>();
        for (ChatGroupMember mem : c.members()) {
            User u = c.users().get(mem.getUserId());
            if (u != null && !u.isDeleted() && names.contains(u.getUsername().toLowerCase())) out.add(mem.getUserId());
        }
        return out;
    }

    private Map<String, Object> frameOf(String type, GroupMessageDto d) {
        Map<String, Object> f = new HashMap<>();
        f.put("type", type);
        f.put("id", d.id().toString());
        f.put("groupId", d.groupId().toString());
        f.put("senderId", d.senderId().toString());
        f.put("senderName", d.senderName());
        f.put("senderAvatarUrl", d.senderAvatarUrl() == null ? "" : d.senderAvatarUrl());
        f.put("content", d.content());
        f.put("attachmentUrl", d.attachmentUrl() == null ? "" : d.attachmentUrl());
        f.put("sentAt", d.sentAt().toString());
        if (d.replyTo() != null) {
            GroupMessageDto.Reply r = d.replyTo();
            Map<String, Object> rm = new HashMap<>();
            rm.put("messageId", r.messageId().toString());
            rm.put("senderId", r.senderId().toString());
            rm.put("senderName", r.senderName());
            rm.put("snippet", r.snippet() == null ? "" : r.snippet());
            rm.put("attachmentUrl", r.attachmentUrl() == null ? "" : r.attachmentUrl());
            rm.put("deleted", r.deleted());
            f.put("replyTo", rm);
        }
        f.put("mentions", d.mentions().stream().map(UUID::toString).toList());
        return f;
    }

    /** Live frame to online members; a closed-app notification (if configured) to the rest. The sender gets an ack instead. */
    private void deliver(ChatGroup group, ChatGroupMessage m, GroupMessageDto dto, Ctx ctx) {
        Map<String, Object> frame = frameOf("group_chat", dto);
        for (ChatGroupMember mem : ctx.members()) {
            UUID uid = mem.getUserId();
            if (uid.equals(m.getSenderId())) continue;
            if (sessionRegistry.isOnline(uid)) {
                sessionRegistry.send(uid, frame);
            } else if (webPush != null) {
                try {
                    webPush.notifyGroupMessage(uid, group.getId(), group.getName(), dto.senderName(),
                            dto.attachmentUrl() == null ? dto.content() : null, dto.mentions().contains(uid));
                } catch (RuntimeException ignored) { /* notifications are best-effort */ }
            }
        }
    }

    private List<GroupMessageDto.Reaction> broadcastReactions(UUID groupId, UUID messageId) {
        List<GroupMessageDto.Reaction> list = reactionRepository.findByMessageId(messageId).stream()
                .map(r -> new GroupMessageDto.Reaction(r.getUserId(), r.getReactionType())).toList();
        Map<String, Object> frame = new HashMap<>();
        frame.put("type", "group_reaction");
        frame.put("groupId", groupId.toString());
        frame.put("messageId", messageId.toString());
        frame.put("reactions", list.stream().map(r -> Map.of("userId", r.userId().toString(), "reactionType", r.reactionType())).toList());
        broadcastGroupEvent(groupId, frame);
        return list;
    }

    private void removeFileAfterCommit(String url) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { storageService.delete(url); }
            });
        } else {
            storageService.delete(url);
        }
    }

    private void notifyMembership(UUID groupId, String type, UUID affectedUserId) {
        Map<String, Object> frame = Map.of("type", type, "groupId", groupId.toString(), "userId", affectedUserId.toString());
        broadcastGroupEvent(groupId, frame);
        if (sessionRegistry.isOnline(affectedUserId)) sessionRegistry.send(affectedUserId, frame);
    }

    private void broadcastGroupEvent(UUID groupId, Map<String, Object> frame) {
        for (ChatGroupMember member : memberRepository.findByGroupIdOrderByJoinedAtAsc(groupId)) {
            if (sessionRegistry.isOnline(member.getUserId())) sessionRegistry.send(member.getUserId(), frame);
        }
    }
}
