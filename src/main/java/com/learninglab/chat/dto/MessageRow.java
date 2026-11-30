package com.learninglab.chat.dto;

import java.time.Instant;
import java.util.UUID;

/** Flat JPQL projection for history reads: no entities, so no password_hash or lazy proxies are loaded. */
public record MessageRow(UUID id, Long seq, UUID roomId, UUID senderId, String senderUsername, String content,
                         Instant createdAt) {

    public ChatMessageResponse toResponse() {
        return new ChatMessageResponse(id, seq, roomId, new UserSummary(senderId, senderUsername), content, createdAt);
    }
}
