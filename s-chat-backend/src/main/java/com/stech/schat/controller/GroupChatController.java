package com.stech.schat.controller;

import com.stech.schat.dto.*;
import com.stech.schat.service.GroupChatService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/chat/groups")
public class GroupChatController {

    public record UpdateGroupRequest(@Size(max = 80) String name, @Size(max = 512) String avatarUrl) {}
    public record EditMessageRequest(@NotBlank @Size(max = 5000) String content) {}
    public record ReactionRequest(@NotBlank @Size(max = 16) String reactionType) {}

    private final GroupChatService groupChatService;

    public GroupChatController(GroupChatService groupChatService) {
        this.groupChatService = groupChatService;
    }

    @GetMapping
    public ResponseEntity<List<GroupSummaryDto>> list(Authentication auth) {
        return ResponseEntity.ok(groupChatService.list(currentUserId(auth)));
    }

    @PostMapping
    public ResponseEntity<GroupDetailsDto> create(Authentication auth, @Valid @RequestBody CreateGroupRequest request) {
        return ResponseEntity.ok(groupChatService.create(currentUserId(auth), request));
    }

    @GetMapping("/{groupId}")
    public ResponseEntity<GroupDetailsDto> details(Authentication auth, @PathVariable UUID groupId) {
        return ResponseEntity.ok(groupChatService.details(currentUserId(auth), groupId));
    }

    @PatchMapping("/{groupId}")
    public ResponseEntity<GroupDetailsDto> update(Authentication auth, @PathVariable UUID groupId, @Valid @RequestBody UpdateGroupRequest request) {
        return ResponseEntity.ok(groupChatService.updateGroup(currentUserId(auth), groupId, request.name(), request.avatarUrl()));
    }

    @GetMapping("/{groupId}/messages")
    public ResponseEntity<List<GroupMessageDto>> history(Authentication auth,
                                                          @PathVariable UUID groupId,
                                                          @RequestParam(defaultValue = "0") int page,
                                                          @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(groupChatService.history(currentUserId(auth), groupId, page, size));
    }

    @PostMapping("/{groupId}/messages")
    public ResponseEntity<GroupMessageDto> send(Authentication auth,
                                                @PathVariable UUID groupId,
                                                @Valid @RequestBody SendGroupMessageRequest request) {
        return ResponseEntity.ok(groupChatService.sendMessage(currentUserId(auth), groupId,
                request.content(), request.attachmentUrl(), request.replyToMessageId(), request.clientMessageId()));
    }

    @PatchMapping("/{groupId}/messages/{messageId}")
    public ResponseEntity<GroupMessageDto> edit(Authentication auth, @PathVariable UUID groupId, @PathVariable UUID messageId,
                                                @Valid @RequestBody EditMessageRequest request) {
        return ResponseEntity.ok(groupChatService.editMessage(currentUserId(auth), groupId, messageId, request.content()));
    }

    @DeleteMapping("/{groupId}/messages/{messageId}")
    public ResponseEntity<GroupMessageDto> delete(Authentication auth, @PathVariable UUID groupId, @PathVariable UUID messageId) {
        return ResponseEntity.ok(groupChatService.deleteMessage(currentUserId(auth), groupId, messageId));
    }

    @PostMapping("/{groupId}/messages/{messageId}/reactions")
    public ResponseEntity<List<GroupMessageDto.Reaction>> react(Authentication auth, @PathVariable UUID groupId, @PathVariable UUID messageId,
                                                                @Valid @RequestBody ReactionRequest request) {
        return ResponseEntity.ok(groupChatService.react(currentUserId(auth), groupId, messageId, request.reactionType()));
    }

    @DeleteMapping("/{groupId}/messages/{messageId}/reactions")
    public ResponseEntity<List<GroupMessageDto.Reaction>> unreact(Authentication auth, @PathVariable UUID groupId, @PathVariable UUID messageId) {
        return ResponseEntity.ok(groupChatService.unreact(currentUserId(auth), groupId, messageId));
    }

    @GetMapping("/{groupId}/messages/{messageId}/readers")
    public ResponseEntity<GroupChatService.Readers> readers(Authentication auth, @PathVariable UUID groupId, @PathVariable UUID messageId) {
        return ResponseEntity.ok(groupChatService.readers(currentUserId(auth), groupId, messageId));
    }

    @PostMapping("/{groupId}/read")
    public ResponseEntity<Void> markRead(Authentication auth, @PathVariable UUID groupId) {
        groupChatService.markRead(currentUserId(auth), groupId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{groupId}/members")
    public ResponseEntity<Void> addMember(Authentication auth,
                                          @PathVariable UUID groupId,
                                          @Valid @RequestBody AddGroupMemberRequest request) {
        groupChatService.addMember(currentUserId(auth), groupId, request.userId());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{groupId}/members/{userId}")
    public ResponseEntity<Void> removeMember(Authentication auth,
                                             @PathVariable UUID groupId,
                                             @PathVariable UUID userId) {
        groupChatService.removeMember(currentUserId(auth), groupId, userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{groupId}/members/{userId}/admin")
    public ResponseEntity<Void> promote(Authentication auth,
                                        @PathVariable UUID groupId,
                                        @PathVariable UUID userId) {
        groupChatService.promote(currentUserId(auth), groupId, userId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{groupId}/members/{userId}/admin")
    public ResponseEntity<Void> demote(Authentication auth,
                                       @PathVariable UUID groupId,
                                       @PathVariable UUID userId) {
        groupChatService.demote(currentUserId(auth), groupId, userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{groupId}/ownership/{userId}")
    public ResponseEntity<Void> transferOwnership(Authentication auth,
                                                   @PathVariable UUID groupId,
                                                   @PathVariable UUID userId) {
        groupChatService.transferOwnership(currentUserId(auth), groupId, userId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{groupId}/me")
    public ResponseEntity<Void> leave(Authentication auth, @PathVariable UUID groupId) {
        groupChatService.leave(currentUserId(auth), groupId);
        return ResponseEntity.noContent().build();
    }

    private static UUID currentUserId(Authentication auth) {
        return UUID.fromString(String.valueOf(auth.getPrincipal()));
    }
}
