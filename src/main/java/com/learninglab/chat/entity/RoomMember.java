package com.learninglab.chat.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.MapsId;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "room_members")
public class RoomMember {

    @EmbeddedId
    private RoomMemberId id;

    // @MapsId: the FK column is the same column as the matching part of the composite id.
    @ManyToOne(fetch = FetchType.LAZY)
    @MapsId("roomId")
    private ChatRoom room;

    @ManyToOne(fetch = FetchType.LAZY)
    @MapsId("userId")
    private User user;

    @Column(name = "joined_at", nullable = false, updatable = false)
    private Instant joinedAt;

    protected RoomMember() {
    }

    public RoomMember(ChatRoom room, User user) {
        this.id = new RoomMemberId(room.getId(), user.getId());
        this.room = room;
        this.user = user;
    }

    @PrePersist
    void onCreate() {
        this.joinedAt = Instant.now();
    }

    public RoomMemberId getId() { return id; }

    public ChatRoom getRoom() { return room; }

    public User getUser() { return user; }

    public Instant getJoinedAt() { return joinedAt; }
}
