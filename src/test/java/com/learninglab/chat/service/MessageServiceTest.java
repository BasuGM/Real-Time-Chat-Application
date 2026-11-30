package com.learninglab.chat.service;

import com.learninglab.chat.dto.ChatMessageResponse;
import com.learninglab.chat.dto.MessagePage;
import com.learninglab.chat.dto.MessageRow;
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
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
        when(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(room));
        when(memberRepository.existsByIdRoomIdAndIdUserId(roomId, senderId)).thenReturn(true);
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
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
        when(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.of(new ChatRoom("r", new User("u", "u@e.com", "x"))));
        when(memberRepository.existsByIdRoomIdAndIdUserId(roomId, senderId)).thenReturn(false);

        assertThatThrownBy(() -> service.send(roomId, senderId, "hi")).isInstanceOf(NotRoomMemberException.class);
        verify(messageRepository, never()).saveAndFlush(any());
        verify(messageRepository, never()).save(any());
    }

    @Test
    void missingRoomThrowsRoomNotFound() {
        when(roomRepository.findByIdForUpdate(roomId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.send(roomId, senderId, "hi")).isInstanceOf(RoomNotFoundException.class);
        verify(messageRepository, never()).saveAndFlush(any());
    }

    // ---- history ----

    private MessageRow row(long seq) {
        return new MessageRow(UUID.randomUUID(), seq, roomId, senderId, "bob", "m" + seq, Instant.EPOCH);
    }

    /** Rows as the DB returns them: seq DESC, from {@code top} down, {@code count} rows. */
    private List<MessageRow> rowsDesc(long top, int count) {
        List<MessageRow> rows = new ArrayList<>();
        for (long s = top; s > top - count; s--) {
            rows.add(row(s));
        }
        return rows;
    }

    private void asMember() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.existsByIdRoomIdAndIdUserId(roomId, senderId)).thenReturn(true);
    }

    @Test
    void afterModeIsAscendingWithNextAfterAndHasMore() {
        asMember();
        when(messageRepository.findAfter(eq(roomId), eq(10L), any(Limit.class)))
                .thenReturn(List.of(row(11), row(12), row(13), row(14))); // limit 3 + 1 extra

        MessagePage page = service.history(roomId, senderId, null, 10L, 3);

        assertThat(page.messages()).extracting(ChatMessageResponse::seq).containsExactly(11L, 12L, 13L);
        assertThat(page.hasMore()).isTrue();
        assertThat(page.nextAfter()).isEqualTo(13L);
        assertThat(page.nextBefore()).isNull();
    }

    @Test
    void afterModeWithNothingNewIsEmptyWithNullCursors() {
        asMember();
        when(messageRepository.findAfter(eq(roomId), eq(99L), any(Limit.class))).thenReturn(List.of());

        MessagePage page = service.history(roomId, senderId, null, 99L, 50);

        assertThat(page.messages()).isEmpty();
        assertThat(page.hasMore()).isFalse();
        assertThat(page.nextAfter()).isNull();
        assertThat(page.nextBefore()).isNull();
    }

    @Test
    void afterModeRejectsNonMember() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        assertThatThrownBy(() -> service.history(roomId, senderId, null, 1L, 50))
                .isInstanceOf(NotRoomMemberException.class);
    }

    @Test
    void historyHasMoreWhenExtraRowReturnedAndDropsIt() {
        asMember();
        when(messageRepository.findNewest(roomId, Limit.of(4))).thenReturn(rowsDesc(10, 4)); // limit 3 + 1

        MessagePage page = service.history(roomId, senderId, null, null, 3);

        assertThat(page.hasMore()).isTrue();
        assertThat(page.messages()).extracting(ChatMessageResponse::seq).containsExactly(8L, 9L, 10L);
    }

    @Test
    void historyHasNoMoreWhenRowsFitInLimit() {
        asMember();
        when(messageRepository.findNewest(roomId, Limit.of(4))).thenReturn(rowsDesc(10, 3)); // exactly limit

        MessagePage page = service.history(roomId, senderId, null, null, 3);

        assertThat(page.hasMore()).isFalse();
        assertThat(page.messages()).hasSize(3);
    }

    @Test
    void historyIsAscendingAndNextBeforeIsOldestSeqAndMapsFields() {
        asMember();
        when(messageRepository.findBefore(eq(roomId), eq(50L), eq(Limit.of(4)))).thenReturn(rowsDesc(49, 4));

        MessagePage page = service.history(roomId, senderId, 50L, null, 3);

        assertThat(page.messages()).extracting(ChatMessageResponse::seq).containsExactly(47L, 48L, 49L);
        assertThat(page.nextBefore()).isEqualTo(47L);
        ChatMessageResponse first = page.messages().get(0);
        assertThat(first.roomId()).isEqualTo(roomId);
        assertThat(first.sender().id()).isEqualTo(senderId);
        assertThat(first.sender().username()).isEqualTo("bob");
        assertThat(first.content()).isEqualTo("m47");
        verify(messageRepository, never()).findNewest(any(), any());
    }

    @Test
    void historyOfEmptyRoomIsEmptyWithNullCursor() {
        asMember();
        when(messageRepository.findNewest(roomId, Limit.of(51))).thenReturn(List.of());

        MessagePage page = service.history(roomId, senderId, null, null, 50);

        assertThat(page.messages()).isEmpty();
        assertThat(page.nextBefore()).isNull();
        assertThat(page.hasMore()).isFalse();
    }

    @Test
    void historyRejectsNonMember() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.existsByIdRoomIdAndIdUserId(roomId, senderId)).thenReturn(false);

        assertThatThrownBy(() -> service.history(roomId, senderId, null, null, 50))
                .isInstanceOf(NotRoomMemberException.class);
        verify(messageRepository, never()).findNewest(any(), any());
    }

    @Test
    void historyRejectsMissingRoom() {
        when(roomRepository.existsById(roomId)).thenReturn(false);

        assertThatThrownBy(() -> service.history(roomId, senderId, null, null, 50))
                .isInstanceOf(RoomNotFoundException.class);
        verify(messageRepository, never()).findNewest(any(), any());
    }
}
