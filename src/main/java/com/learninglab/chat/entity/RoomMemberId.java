package com.learninglab.chat.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.io.Serializable;
import java.util.UUID;

@Embeddable
public record RoomMemberId(
        @Column(name = "room_id") UUID roomId,
        @Column(name = "user_id") UUID userId) implements Serializable {
}
