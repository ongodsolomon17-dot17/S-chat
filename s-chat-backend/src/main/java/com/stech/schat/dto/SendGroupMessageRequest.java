package com.stech.schat.dto;

import jakarta.validation.constraints.Size;

import java.util.UUID;

public record SendGroupMessageRequest(
        @Size(max = 5000) String content,
        @Size(max = 2048) String attachmentUrl,
        UUID replyToMessageId,
        @Size(max = 64) String clientMessageId
) {}
