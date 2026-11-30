package com.learninglab.chat.dto;

import com.learninglab.chat.entity.Message;

import java.time.Instant;
import java.util.UUID;

public record ChatMessageResponse(UUID id, Long seq, UUID roomId, UserSummary sender, String content,
                                  Instant createdAt) {

    public static ChatMessageResponse from(Message m) {
        return new ChatMessageResponse(m.getId(), m.getSeq(), m.getRoom().getId(),
                UserSummary.from(m.getSender()), m.getContent(), m.getCreatedAt());
    }
}
