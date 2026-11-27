package com.learninglab.chat.dto;

import java.time.Instant;
import java.util.UUID;

public record MemberResponse(UUID userId, String username, Instant joinedAt) {
}
