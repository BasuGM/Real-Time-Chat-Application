package com.learninglab.chat.service;

import com.learninglab.chat.dto.CreateRoomRequest;
import com.learninglab.chat.dto.RoomResponse;
import com.learninglab.chat.entity.ChatRoom;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.DuplicateRoomException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.exception.UserNotFoundException;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.RoomMemberRepository;
import com.learninglab.chat.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RoomServiceTest {

    @Mock
    ChatRoomRepository roomRepository;

    @Mock
    UserRepository userRepository;

    @Mock
    RoomMemberRepository memberRepository;

    @InjectMocks
    RoomService roomService;

    private User user(UUID id) {
        User u = new User("alice", "alice@example.com", "x");
        ReflectionTestUtils.setField(u, "id", id);
        return u;
    }

    @Test
    void createTrimsNameAndSetsCreator() {
        UUID creatorId = UUID.randomUUID();
        User creator = user(creatorId);
        when(userRepository.findById(creatorId)).thenReturn(Optional.of(creator));
        when(roomRepository.saveAndFlush(any(ChatRoom.class))).thenAnswer(i -> i.getArgument(0));

        RoomResponse response = roomService.create(creatorId, new CreateRoomRequest("  General  "));

        ArgumentCaptor<ChatRoom> captor = ArgumentCaptor.forClass(ChatRoom.class);
        verify(roomRepository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getName()).isEqualTo("General");
        assertThat(captor.getValue().getCreatedBy()).isSameAs(creator);
        assertThat(response.name()).isEqualTo("General");
        assertThat(response.createdBy().username()).isEqualTo("alice");
        verify(memberRepository).insertIfAbsent(any(), eq(creatorId));
    }

    @Test
    void duplicateNameThrowsDuplicateRoomException() {
        UUID creatorId = UUID.randomUUID();
        when(userRepository.findById(creatorId)).thenReturn(Optional.of(user(creatorId)));
        when(roomRepository.saveAndFlush(any(ChatRoom.class))).thenThrow(new DataIntegrityViolationException(
                "could not execute statement", new RuntimeException("duplicate key value violates unique "
                + "constraint \"uk_chat_rooms_name_lower\"")));

        assertThatThrownBy(() -> roomService.create(creatorId, new CreateRoomRequest("General")))
                .isInstanceOf(DuplicateRoomException.class)
                .hasMessage("Room name already exists");
        verify(memberRepository, never()).insertIfAbsent(any(), any());
    }

    @Test
    void otherIntegrityViolationIsRethrown() {
        UUID creatorId = UUID.randomUUID();
        when(userRepository.findById(creatorId)).thenReturn(Optional.of(user(creatorId)));
        when(roomRepository.saveAndFlush(any(ChatRoom.class))).thenThrow(new DataIntegrityViolationException(
                "violates foreign key constraint \"fk_chat_rooms_created_by\""));

        assertThatThrownBy(() -> roomService.create(creatorId, new CreateRoomRequest("General")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void missingCreatorThrowsUserNotFound() {
        UUID creatorId = UUID.randomUUID();
        when(userRepository.findById(creatorId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> roomService.create(creatorId, new CreateRoomRequest("General")))
                .isInstanceOf(UserNotFoundException.class);
        verify(roomRepository, never()).saveAndFlush(any());
    }

    @Test
    void getByIdNotFoundThrows() {
        UUID id = UUID.randomUUID();
        when(roomRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> roomService.getById(id)).isInstanceOf(RoomNotFoundException.class);
    }
}
