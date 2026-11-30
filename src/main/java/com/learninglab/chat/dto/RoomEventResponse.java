package com.learninglab.chat.dto;

import java.time.Instant;
import java.util.UUID;

public record RoomEventResponse(String type, UUID roomId, UserSummary user, Instant at) {
}
