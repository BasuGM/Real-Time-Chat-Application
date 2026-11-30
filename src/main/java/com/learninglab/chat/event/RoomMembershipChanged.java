package com.learninglab.chat.event;

import java.time.Instant;
import java.util.UUID;

public record RoomMembershipChanged(UUID roomId, UUID userId, String username, Type type, Instant at) {

    public enum Type { JOINED, LEFT }
}
