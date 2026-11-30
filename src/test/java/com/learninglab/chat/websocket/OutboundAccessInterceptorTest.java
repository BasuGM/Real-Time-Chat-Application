package com.learninglab.chat.websocket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OutboundAccessInterceptorTest {

    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");

    private final StompSessionRegistry sessions = new StompSessionRegistry();
    private final RoomMembershipCache membership = mock(RoomMembershipCache.class);
    private final OutboundAccessInterceptor interceptor =
            new OutboundAccessInterceptor(sessions, membership, Clock.fixed(NOW, ZoneOffset.UTC));
    private final UUID room = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        sessions.register("live", user, NOW.plusSeconds(60));
        sessions.register("expired", user, NOW.minusSeconds(1));
    }

    private Message<byte[]> message(String sessionId, String destination) {
        SimpMessageHeaderAccessor a = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        a.setSessionId(sessionId);
        a.setDestination(destination);
        a.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], a.getMessageHeaders());
    }

    private boolean passes(Message<?> m) {
        return interceptor.preSend(m, null) != null;
    }

    @Test
    void memberPasses() {
        when(membership.isMember(room, user)).thenReturn(true);
        assertThat(passes(message("live", "/topic/rooms/" + room))).isTrue();
        assertThat(passes(message("live", "/topic/rooms/" + room + "/events"))).isTrue();
    }

    @Test
    void nonMemberIsDropped() {
        when(membership.isMember(room, user)).thenReturn(false);
        assertThat(passes(message("live", "/topic/rooms/" + room))).isFalse();
        assertThat(passes(message("live", "/topic/rooms/" + room + "/events"))).isFalse();
    }

    @Test
    void expiredSessionIsDropped() {
        when(membership.isMember(room, user)).thenReturn(true);
        assertThat(passes(message("expired", "/topic/rooms/" + room))).isFalse();
    }

    @Test
    void unknownSessionIsDropped() {
        assertThat(passes(message("nope", "/topic/rooms/" + room))).isFalse();
        assertThat(passes(message(null, "/topic/rooms/" + room))).isFalse();
    }

    @Test
    void privateErrorQueuePassesForNonMemberButNotWhenExpired() {
        when(membership.isMember(room, user)).thenReturn(false);
        assertThat(passes(message("live", "/user/queue/errors"))).isTrue();
        // the broker may deliver the resolved destination instead
        assertThat(passes(message("live", "/queue/errors-userlive"))).isTrue();
        assertThat(passes(message("expired", "/user/queue/errors"))).isFalse();
    }

    @Test
    void nonMessageFramesAreUntouched() {
        StompHeaderAccessor connected = StompHeaderAccessor.create(StompCommand.CONNECTED);
        connected.setSessionId("nope");
        Message<byte[]> m = MessageBuilder.createMessage(new byte[0], connected.getMessageHeaders());
        assertThat(interceptor.preSend(m, null)).isSameAs(m);

        SimpMessageHeaderAccessor heartbeat = SimpMessageHeaderAccessor.create(SimpMessageType.HEARTBEAT);
        Message<byte[]> hb = MessageBuilder.createMessage(new byte[0], heartbeat.getMessageHeaders());
        assertThat(interceptor.preSend(hb, null)).isSameAs(hb);
    }
}
