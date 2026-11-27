package com.learninglab.chat.dto;

import com.learninglab.chat.entity.ChatRoom;

import java.time.Instant;
import java.util.UUID;

public record RoomResponse(UUID id, String name, UserSummary createdBy, Instant createdAt) {

    public static RoomResponse from(ChatRoom room) {
        return new RoomResponse(room.getId(), room.getName(), UserSummary.from(room.getCreatedBy()),
                room.getCreatedAt());
    }
}
