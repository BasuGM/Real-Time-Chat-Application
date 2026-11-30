package com.learninglab.chat.service;

import com.learninglab.chat.dto.MemberResponse;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.event.RoomMembershipChanged;
import com.learninglab.chat.exception.NotRoomMemberException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.exception.UserNotFoundException;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.RoomMemberRepository;
import com.learninglab.chat.repository.UserRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class MembershipService {

    private final ChatRoomRepository roomRepository;
    private final RoomMemberRepository memberRepository;

    private final UserRepository userRepository;
    private final ApplicationEventPublisher events;

    public MembershipService(ChatRoomRepository roomRepository, RoomMemberRepository memberRepository,
                             UserRepository userRepository, ApplicationEventPublisher events) {
        this.roomRepository = roomRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.events = events;
    }

    /** @return true if the user was newly added, false if already a member. */
    @Transactional
    public boolean join(UUID roomId, UUID userId) {
        requireRoom(roomId);
        boolean newlyJoined = memberRepository.insertIfAbsent(roomId, userId) == 1;
        if (newlyJoined) {
            publish(roomId, userId, RoomMembershipChanged.Type.JOINED);
        }
        return newlyJoined;
    }

    /** Idempotent. @return true if the user was a member (and was removed). */
    @Transactional
    public boolean leave(UUID roomId, UUID userId) {
        requireRoom(roomId);
        boolean wasMember = memberRepository.deleteMembership(roomId, userId) == 1;
        if (wasMember) {
            publish(roomId, userId, RoomMembershipChanged.Type.LEFT);
        }
        return wasMember;
    }

    @Transactional(readOnly = true)
    public List<MemberResponse> listMembers(UUID roomId, UUID requesterId) {
        requireRoom(roomId);
        if (!memberRepository.existsByIdRoomIdAndIdUserId(roomId, requesterId)) {
            throw new NotRoomMemberException();
        }
        return memberRepository.findMembers(roomId);
    }

    @Transactional(readOnly = true)
    public boolean isMember(UUID roomId, UUID userId) {
        return memberRepository.existsByIdRoomIdAndIdUserId(roomId, userId);
    }

    // Delivered to RoomEventBroadcaster only after this transaction commits (AFTER_COMMIT listener).
    private void publish(UUID roomId, UUID userId, RoomMembershipChanged.Type type) {
        User user = userRepository.findById(userId).orElseThrow(UserNotFoundException::new);
        events.publishEvent(new RoomMembershipChanged(roomId, userId, user.getUsername(), type, Instant.now()));
    }

    private void requireRoom(UUID roomId) {
        if (!roomRepository.existsById(roomId)) {
            throw new RoomNotFoundException();
        }
    }
}
