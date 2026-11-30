package com.learninglab.chat.service;

import com.learninglab.chat.dto.ChatMessageResponse;
import com.learninglab.chat.entity.ChatRoom;
import com.learninglab.chat.entity.Message;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.NotRoomMemberException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.MessageRepository;
import com.learninglab.chat.repository.RoomMemberRepository;
import com.learninglab.chat.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MessageServiceTest {

    @Mock ChatRoomRepository roomRepository;
    @Mock RoomMemberRepository memberRepository;
    @Mock UserRepository userRepository;
    @Mock MessageRepository messageRepository;

    @InjectMocks MessageService service;

    private final UUID roomId = UUID.randomUUID();
    private final UUID senderId = UUID.randomUUID();

    @Test
    void savesTrimmedContentAndMapsResponse() {
        User sender = new User("bob", "bob@example.com", "x");
        ReflectionTestUtils.setField(sender, "id", senderId);
        ChatRoom room = new ChatRoom("r", sender);
        ReflectionTestUtils.setField(room, "id", roomId);
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.existsByIdRoomIdAndIdUserId(roomId, senderId)).thenReturn(true);
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(roomRepository.getReferenceById(roomId)).thenReturn(room);
        UUID msgId = UUID.randomUUID();
        Instant now = Instant.now();
        when(messageRepository.saveAndFlush(any(Message.class))).thenAnswer(inv -> {
            Message m = inv.getArgument(0);
            ReflectionTestUtils.setField(m, "id", msgId);
            ReflectionTestUtils.setField(m, "seq", 7L);
            ReflectionTestUtils.setField(m, "createdAt", now);
            return m;
        });

        ChatMessageResponse r = service.send(roomId, senderId, "  hello  ");

        ArgumentCaptor<Message> saved = ArgumentCaptor.forClass(Message.class);
        verify(messageRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getContent()).isEqualTo("hello");
        assertThat(r.id()).isEqualTo(msgId);
        assertThat(r.seq()).isEqualTo(7L);
        assertThat(r.roomId()).isEqualTo(roomId);
        assertThat(r.sender().id()).isEqualTo(senderId);
        assertThat(r.sender().username()).isEqualTo("bob");
        assertThat(r.content()).isEqualTo("hello");
        assertThat(r.createdAt()).isEqualTo(now);
    }

    @Test
    void nonMemberIsRejectedAndNothingSaved() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.existsByIdRoomIdAndIdUserId(roomId, senderId)).thenReturn(false);

        assertThatThrownBy(() -> service.send(roomId, senderId, "hi")).isInstanceOf(NotRoomMemberException.class);
        verify(messageRepository, never()).saveAndFlush(any());
        verify(messageRepository, never()).save(any());
    }

    @Test
    void missingRoomThrowsRoomNotFound() {
        when(roomRepository.existsById(roomId)).thenReturn(false);

        assertThatThrownBy(() -> service.send(roomId, senderId, "hi")).isInstanceOf(RoomNotFoundException.class);
        verify(messageRepository, never()).saveAndFlush(any());
    }
}
