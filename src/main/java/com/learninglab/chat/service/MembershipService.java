package com.learninglab.chat.service;

import com.learninglab.chat.dto.MemberResponse;
import com.learninglab.chat.exception.NotRoomMemberException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.RoomMemberRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class MembershipService {

    private final ChatRoomRepository roomRepository;
    private final RoomMemberRepository memberRepository;

    public MembershipService(ChatRoomRepository roomRepository, RoomMemberRepository memberRepository) {
        this.roomRepository = roomRepository;
        this.memberRepository = memberRepository;
    }

    /** @return true if the user was newly added, false if already a member. */
    @Transactional
    public boolean join(UUID roomId, UUID userId) {
        requireRoom(roomId);
        return memberRepository.insertIfAbsent(roomId, userId) == 1;
    }

    /** Idempotent. @return true if the user was a member (and was removed). */
    @Transactional
    public boolean leave(UUID roomId, UUID userId) {
        requireRoom(roomId);
        return memberRepository.deleteMembership(roomId, userId) == 1;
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

    private void requireRoom(UUID roomId) {
        if (!roomRepository.existsById(roomId)) {
            throw new RoomNotFoundException();
        }
    }
}
