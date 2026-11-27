package com.learninglab.chat.service;

import com.learninglab.chat.dto.CreateRoomRequest;
import com.learninglab.chat.dto.PagedResponse;
import com.learninglab.chat.dto.RoomResponse;
import com.learninglab.chat.entity.ChatRoom;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.DuplicateRoomException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.exception.UserNotFoundException;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.UUID;

@Service
public class RoomService {

    private static final String NAME_CONSTRAINT = "uk_chat_rooms_name_lower";

    private final ChatRoomRepository roomRepository;
    private final UserRepository userRepository;

    public RoomService(ChatRoomRepository roomRepository, UserRepository userRepository) {
        this.roomRepository = roomRepository;
        this.userRepository = userRepository;
    }

    // Deliberately NOT @Transactional (same reason as registration): the flush must fail inside
    // this try/catch, not at commit time. createdBy is already loaded, so mapping is safe here.
    public RoomResponse create(UUID creatorId, CreateRoomRequest request) {
        User creator = userRepository.findById(creatorId).orElseThrow(UserNotFoundException::new);
        ChatRoom room = new ChatRoom(request.name().trim(), creator);
        try {
            return RoomResponse.from(roomRepository.saveAndFlush(room));
        } catch (DataIntegrityViolationException e) {
            if (mentionsNameConstraint(e)) {
                throw new DuplicateRoomException();
            }
            throw e;
        }
    }

    // Mapping to DTOs happens inside the transaction; with open-in-view off, lazy data
    // could not be touched afterwards.
    @Transactional(readOnly = true)
    public PagedResponse<RoomResponse> list(Pageable pageable) {
        return PagedResponse.from(roomRepository.findAll(pageable).map(RoomResponse::from));
    }

    @Transactional(readOnly = true)
    public RoomResponse getById(UUID id) {
        return roomRepository.findById(id).map(RoomResponse::from).orElseThrow(RoomNotFoundException::new);
    }

    private boolean mentionsNameConstraint(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c.getMessage() != null && c.getMessage().toLowerCase(Locale.ROOT).contains(NAME_CONSTRAINT)) {
                return true;
            }
        }
        return false;
    }
}
