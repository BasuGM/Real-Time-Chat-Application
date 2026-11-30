package com.learninglab.chat.config;

import com.learninglab.chat.service.MembershipService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.BadJwtException;

import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StompAuthInterceptorTest {

    private final JwtDecoder decoder = mock(JwtDecoder.class);
    private final MembershipService membership = mock(MembershipService.class);
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final com.learninglab.chat.websocket.StompSessionRegistry registry =
            new com.learninglab.chat.websocket.StompSessionRegistry();
    private StompAuthInterceptor interceptor;

    private final UUID userId = UUID.randomUUID();
    private final UUID roomId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        interceptor = new StompAuthInterceptor(decoder, membership, clock, registry);
    }

    private Jwt jwt() {
        return Jwt.withTokenValue("tok").header("alg", "HS256").subject(userId.toString())
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
    }

    private Message<byte[]> frame(StompCommand command, String destination, String authHeader, Principal user) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (destination != null) {
            accessor.setDestination(destination);
        }
        if (authHeader != null) {
            accessor.addNativeHeader("Authorization", authHeader);
        }
        if (user != null) {
            accessor.setUser(user);
            // what CONNECT stored for this session: token valid for another minute
            accessor.setSessionAttributes(new HashMap<>(Map.of(StompAuthInterceptor.EXPIRES_AT_ATTR, NOW.plusSeconds(60))));
        }
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private static JwtValidationException expired() {
        return new JwtValidationException("expired", List.of(new OAuth2Error("invalid_token", "Jwt expired", null)));
    }

    private Principal user() {
        return new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(jwt());
    }

    @Test
    void connectWithValidTokenSetsUser() {
        when(decoder.decode("tok")).thenReturn(jwt());
        Message<?> in = frame(StompCommand.CONNECT, null, "Bearer tok", null);

        Message<?> out = interceptor.preSend(in, null);

        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(out, StompHeaderAccessor.class);
        assertThat(accessor.getUser()).isNotNull();
        assertThat(accessor.getUser().getName()).isEqualTo(userId.toString());
    }

    @Test
    void connectWithoutHeaderIsRejected() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, null, null, null), null))
                .isInstanceOf(MessagingException.class).hasMessage("Authentication required");
        verify(decoder, never()).decode(any());
    }

    @Test
    void connectWithNonBearerHeaderIsRejected() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, null, "Basic abc", null), null))
                .isInstanceOf(MessagingException.class).hasMessage("Authentication required");
    }

    @Test
    void connectWithBadTokenIsRejected() {
        when(decoder.decode("garbage")).thenThrow(new BadJwtException("bad"));
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, null, "Bearer garbage", null), null))
                .isInstanceOf(MessagingException.class).hasMessage("Invalid or expired token");
    }

    @Test
    void connectWithExpiredTokenIsRejected() {
        when(decoder.decode("old")).thenThrow(expired());
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, null, "Bearer old", null), null))
                .isInstanceOf(MessagingException.class).hasMessage("Invalid or expired token");
    }

    @Test
    void subscribeAsMemberIsAllowed() {
        when(membership.isMember(roomId, userId)).thenReturn(true);
        Message<?> in = frame(StompCommand.SUBSCRIBE, "/topic/rooms/" + roomId, null, user());
        assertThat(interceptor.preSend(in, null)).isSameAs(in);
    }

    @Test
    void subscribeToEventsAsMemberIsAllowed() {
        when(membership.isMember(roomId, userId)).thenReturn(true);
        Message<?> in = frame(StompCommand.SUBSCRIBE, "/topic/rooms/" + roomId + "/events", null, user());
        assertThat(interceptor.preSend(in, null)).isSameAs(in);
    }

    @Test
    void subscribeAsNonMemberIsRejected() {
        when(membership.isMember(roomId, userId)).thenReturn(false);
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/topic/rooms/" + roomId, null, user()), null))
                .isInstanceOf(MessagingException.class).hasMessage("You are not a member of this room");
    }

    @Test
    void subscribeToMalformedOrUnknownDestinationIsRejected() {
        for (String dest : List.of("/topic/rooms/not-a-uuid", "/topic/other", "/queue/x",
                "/topic/rooms/" + roomId + "/extra", "/topic/rooms/" + roomId + "/events/x")) {
            assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, dest, null, user()), null))
                    .as(dest).isInstanceOf(MessagingException.class).hasMessage("Unknown destination");
        }
        verify(membership, never()).isMember(any(), any());
    }

    @Test
    void subscribeWithUuidShapedButInvalidIdIsRejectedAsNotMember() {
        String bogus = "zzzzzzzz-zzzz-zzzz-zzzz-zzzzzzzzzzzz"; // 36 chars but not hex -> no regex match
        String dashes = "-".repeat(36); // matches regex, not a UUID
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/topic/rooms/" + bogus, null, user()), null))
                .hasMessage("Unknown destination");
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/topic/rooms/" + dashes, null, user()), null))
                .hasMessage("You are not a member of this room");
    }

    @Test
    void subscribeWithoutUserIsRejected() {
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SUBSCRIBE, "/topic/rooms/" + roomId, null, null), null))
                .isInstanceOf(MessagingException.class).hasMessage("Authentication required");
        verify(membership, never()).isMember(any(), any());
    }

    @Test
    void sendToTopicIsRejected() {
        assertThatThrownBy(() -> interceptor.preSend(
                frame(StompCommand.SEND, "/topic/rooms/" + roomId, null, user()), null))
                .isInstanceOf(MessagingException.class).hasMessage("Unknown destination");
    }

    @Test
    void sendToAppIsAllowed() {
        Message<?> in = frame(StompCommand.SEND, "/app/rooms/" + roomId + "/send", null, user());
        assertThat(interceptor.preSend(in, null)).isSameAs(in);
    }

    @Test
    void sendWithoutUserIsRejected() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SEND, "/app/x", null, null), null))
                .hasMessage("Authentication required");
    }

    @Test
    void subscribeToOwnErrorQueueIsAllowedWithoutMembershipCheck() {
        Message<?> in = frame(StompCommand.SUBSCRIBE, "/user/queue/errors", null, user());
        assertThat(interceptor.preSend(in, null)).isSameAs(in);
        verify(membership, never()).isMember(any(), any());
    }

    @Test
    void subscribeToErrorQueueWithoutUserIsRejected() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/user/queue/errors", null, null), null))
                .hasMessage("Authentication required");
    }

    @Test
    void subscribeToOtherUserQueuesIsRejected() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, "/user/queue/other", null, user()), null))
                .hasMessage("Unknown destination");
    }

    @Test
    void disconnectWithoutUserIsAllowed() {
        Message<?> in = frame(StompCommand.DISCONNECT, null, null, null);
        assertThat(interceptor.preSend(in, null)).isSameAs(in);
    }

    private Message<?> frameWithExp(StompCommand command, String destination, Instant exp) {
        Message<byte[]> m = frame(command, destination, null, user());
        StompHeaderAccessor a = MessageHeaderAccessor.getAccessor(m, StompHeaderAccessor.class);
        a.getSessionAttributes().put(StompAuthInterceptor.EXPIRES_AT_ATTR, exp);
        return m;
    }

    @Test
    void connectStoresTokenExpiryInSessionAttributes() {
        Instant exp = NOW.plusSeconds(60);
        when(decoder.decode("tok")).thenReturn(Jwt.withTokenValue("tok").header("alg", "HS256")
                .subject(userId.toString()).issuedAt(NOW).expiresAt(exp).build());
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.addNativeHeader("Authorization", "Bearer tok");
        accessor.setSessionAttributes(new HashMap<>());
        accessor.setLeaveMutable(true);

        interceptor.preSend(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()), null);

        assertThat(accessor.getSessionAttributes()).containsEntry(StompAuthInterceptor.EXPIRES_AT_ATTR, exp);
    }

    @Test
    void sendWithExpiredTokenIsRejected() {
        Message<?> in = frameWithExp(StompCommand.SEND, "/app/rooms/" + roomId + "/send", NOW.minusSeconds(1));
        assertThatThrownBy(() -> interceptor.preSend(in, null))
                .isInstanceOf(MessagingException.class).hasMessage("Token expired, reconnect with a new token");
    }

    @Test
    void sendWithUnexpiredTokenIsAllowed() {
        Message<?> in = frameWithExp(StompCommand.SEND, "/app/rooms/" + roomId + "/send", NOW.plusSeconds(1));
        assertThat(interceptor.preSend(in, null)).isSameAs(in);
    }

    @Test
    void subscribeWithExpiredTokenIsRejectedBeforeMembershipCheck() {
        Message<?> in = frameWithExp(StompCommand.SUBSCRIBE, "/topic/rooms/" + roomId, NOW.minusSeconds(1));
        assertThatThrownBy(() -> interceptor.preSend(in, null))
                .isInstanceOf(MessagingException.class).hasMessage("Token expired, reconnect with a new token");
        verify(membership, never()).isMember(any(), any());
    }
}
