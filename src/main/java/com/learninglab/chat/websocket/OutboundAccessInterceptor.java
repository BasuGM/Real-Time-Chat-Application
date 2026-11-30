package com.learninglab.chat.websocket;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Last gate before a MESSAGE frame is written to a client. SUBSCRIBE is checked once, but a subscription outlives
 * both membership and the token, so each delivery is re-checked: unknown/expired session -> dropped; room topic
 * frames also require current membership. Everything else (e.g. the private error queue) only needs a live session,
 * so a non-member still hears about their own errors. Returning null drops the frame; the connection stays open.
 */
@Component
public class OutboundAccessInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(OutboundAccessInterceptor.class);
    private static final Pattern ROOM_TOPIC =
            Pattern.compile("^/topic/rooms/([0-9a-fA-F-]{36})(/events)?$");

    private final StompSessionRegistry sessions;
    private final RoomMembershipCache membership;
    private final Clock clock;

    public OutboundAccessInterceptor(StompSessionRegistry sessions, RoomMembershipCache membership, Clock clock) {
        this.sessions = sessions;
        this.membership = membership;
        this.clock = clock;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        MessageHeaders headers = message.getHeaders();
        if (SimpMessageHeaderAccessor.getMessageType(headers) != SimpMessageType.MESSAGE) {
            return message; // CONNECTED, RECEIPT, ERROR, heartbeats...
        }
        String sessionId = SimpMessageHeaderAccessor.getSessionId(headers);
        String destination = SimpMessageHeaderAccessor.getDestination(headers);
        Optional<StompSessionRegistry.SessionInfo> info = sessionId == null ? Optional.empty() : sessions.find(sessionId);
        if (info.isEmpty()) {
            log.debug("Dropping outbound frame to {}: unknown session {}", destination, sessionId);
            return null;
        }
        if (clock.instant().isAfter(info.get().expiresAt())) {
            log.debug("Dropping outbound frame to {}: token of session {} expired", destination, sessionId);
            return null;
        }
        Matcher m = destination == null ? null : ROOM_TOPIC.matcher(destination);
        if (m != null && m.matches()
                && !membership.isMember(UUID.fromString(m.group(1)), info.get().userId())) {
            log.debug("Dropping outbound frame to {}: user {} is no longer a member", destination, info.get().userId());
            return null;
        }
        return message;
    }
}
