package com.learninglab.chat.websocket;

import com.learninglab.chat.event.RoomMembershipChanged;
import com.learninglab.chat.event.RoomMembershipChanged.Type;
import com.learninglab.chat.repository.RoomMemberRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RoomMembershipCacheTest {

    private final RoomMemberRepository repo = mock(RoomMemberRepository.class);
    private final RoomMembershipCache cache = new RoomMembershipCache(repo);
    private final UUID room = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    private RoomMembershipChanged event(UUID user, Type type) {
        return new RoomMembershipChanged(room, user, "x", type, Instant.now());
    }

    @Test
    void loadsOnceForRepeatedLookups() {
        when(repo.findUserIdsByRoomId(room)).thenReturn(List.of(alice));

        assertThat(cache.isMember(room, alice)).isTrue();
        assertThat(cache.isMember(room, alice)).isTrue();
        assertThat(cache.isMember(room, bob)).isFalse();

        verify(repo, times(1)).findUserIdsByRoomId(room);
    }

    @Test
    void joinedAndLeftUpdateACachedRoom() {
        when(repo.findUserIdsByRoomId(room)).thenReturn(List.of(alice));
        cache.isMember(room, alice);

        cache.onMembershipChanged(event(bob, Type.JOINED));
        assertThat(cache.isMember(room, bob)).isTrue();

        cache.onMembershipChanged(event(alice, Type.LEFT));
        assertThat(cache.isMember(room, alice)).isFalse();
        assertThat(cache.isMember(room, bob)).isTrue();

        verify(repo, times(1)).findUserIdsByRoomId(room); // events never trigger a reload
    }

    @Test
    void eventForUncachedRoomDoesNotCreateAnEntry() {
        cache.onMembershipChanged(event(bob, Type.JOINED));

        assertThat(cache.isCached(room)).isFalse();
        verifyNoInteractions(repo);

        // and a later lookup reads the DB, not just the single event user
        when(repo.findUserIdsByRoomId(room)).thenReturn(List.of(alice, bob));
        assertThat(cache.isMember(room, alice)).isTrue();
    }
}
