package com.learninglab.chat.service;

import com.learninglab.chat.dto.MemberResponse;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.event.RoomMembershipChanged;
import com.learninglab.chat.exception.NotRoomMemberException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.RoomMemberRepository;
import com.learninglab.chat.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MembershipServiceTest {

    @Mock
    ChatRoomRepository roomRepository;

    @Mock
    RoomMemberRepository memberRepository;

    @Mock
    UserRepository userRepository;

    @Mock
    ApplicationEventPublisher events;

    @InjectMocks
    MembershipService service;

    private final UUID roomId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @Test
    void joinNewMemberReturnsTrue() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.insertIfAbsent(roomId, userId)).thenReturn(1);
        when(userRepository.findById(userId)).thenReturn(Optional.of(new User("bob", "bob@example.com", "x")));

        assertThat(service.join(roomId, userId)).isTrue();
    }

    @Test
    void joinWhenAlreadyMemberReturnsFalse() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.insertIfAbsent(roomId, userId)).thenReturn(0);

        assertThat(service.join(roomId, userId)).isFalse();
    }

    @Test
    void leaveReturnsWhetherUserWasMember() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.deleteMembership(roomId, userId)).thenReturn(1, 0);
        when(userRepository.findById(userId)).thenReturn(Optional.of(new User("bob", "bob@example.com", "x")));

        assertThat(service.leave(roomId, userId)).isTrue();
        assertThat(service.leave(roomId, userId)).isFalse();
    }

    @Test
    void listMembersReturnsProjection() {
        List<MemberResponse> members = List.of(new MemberResponse(userId, "alice", Instant.now()));
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.existsByIdRoomIdAndIdUserId(roomId, userId)).thenReturn(true);
        when(memberRepository.findMembers(roomId)).thenReturn(members);

        assertThat(service.listMembers(roomId, userId)).isEqualTo(members);
    }

    @Test
    void listByNonMemberThrowsNotRoomMember() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.existsByIdRoomIdAndIdUserId(roomId, userId)).thenReturn(false);

        assertThatThrownBy(() -> service.listMembers(roomId, userId)).isInstanceOf(NotRoomMemberException.class);
        verify(memberRepository, org.mockito.Mockito.never()).findMembers(roomId);
    }

    @Test
    void missingRoomThrowsRoomNotFoundForAllOperations() {
        when(roomRepository.existsById(roomId)).thenReturn(false);

        assertThatThrownBy(() -> service.join(roomId, userId)).isInstanceOf(RoomNotFoundException.class);
        assertThatThrownBy(() -> service.leave(roomId, userId)).isInstanceOf(RoomNotFoundException.class);
        assertThatThrownBy(() -> service.listMembers(roomId, userId)).isInstanceOf(RoomNotFoundException.class);
        verifyNoInteractions(memberRepository);
    }

    @Test
    void newJoinPublishesJoinedEvent() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.insertIfAbsent(roomId, userId)).thenReturn(1);
        when(userRepository.findById(userId)).thenReturn(Optional.of(new User("bob", "bob@example.com", "x")));

        service.join(roomId, userId);

        ArgumentCaptor<RoomMembershipChanged> captor = ArgumentCaptor.forClass(RoomMembershipChanged.class);
        verify(events).publishEvent(captor.capture());
        RoomMembershipChanged e = captor.getValue();
        assertThat(e.type()).isEqualTo(RoomMembershipChanged.Type.JOINED);
        assertThat(e.roomId()).isEqualTo(roomId);
        assertThat(e.userId()).isEqualTo(userId);
        assertThat(e.username()).isEqualTo("bob");
        assertThat(e.at()).isNotNull();
    }

    @Test
    void repeatJoinPublishesNothing() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.insertIfAbsent(roomId, userId)).thenReturn(0);

        service.join(roomId, userId);

        verify(events, never()).publishEvent(org.mockito.ArgumentMatchers.<Object>any());
    }

    @Test
    void realLeavePublishesLeftEvent() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.deleteMembership(roomId, userId)).thenReturn(1);
        when(userRepository.findById(userId)).thenReturn(Optional.of(new User("bob", "bob@example.com", "x")));

        service.leave(roomId, userId);

        ArgumentCaptor<RoomMembershipChanged> captor = ArgumentCaptor.forClass(RoomMembershipChanged.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getValue().type()).isEqualTo(RoomMembershipChanged.Type.LEFT);
        assertThat(captor.getValue().username()).isEqualTo("bob");
    }

    @Test
    void leaveByNonMemberPublishesNothing() {
        when(roomRepository.existsById(roomId)).thenReturn(true);
        when(memberRepository.deleteMembership(roomId, userId)).thenReturn(0);

        service.leave(roomId, userId);

        verify(events, never()).publishEvent(org.mockito.ArgumentMatchers.<Object>any());
    }
}
