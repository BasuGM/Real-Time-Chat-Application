package com.learninglab.chat.config;

import com.learninglab.chat.service.MembershipService;
import com.learninglab.chat.websocket.StompSessionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Authenticates STOMP CONNECT frames (JWT) and authorizes SUBSCRIBE/SEND by destination.
 * Deny-by-default: anything not explicitly allowed is rejected.
 */
@Component
public class StompAuthInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(StompAuthInterceptor.class);
    private static final Pattern ROOM_TOPIC =
            Pattern.compile("^/topic/rooms/([0-9a-fA-F-]{36})(/events)?$");

    private static final String USER_ERRORS = "/user/queue/errors";

    private final JwtDecoder jwtDecoder;
    static final String EXPIRES_AT_ATTR = "jwtExpiresAt";

    private final MembershipService membershipService;
    private final Clock clock;
    private final StompSessionRegistry sessionRegistry;

    public StompAuthInterceptor(JwtDecoder jwtDecoder, MembershipService membershipService, Clock clock,
                                StompSessionRegistry sessionRegistry) {
        this.sessionRegistry = sessionRegistry;
        this.jwtDecoder = jwtDecoder;
        this.membershipService = membershipService;
        this.clock = clock;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }
        StompCommand command = accessor.getCommand();
        if (StompCommand.CONNECT.equals(command) || StompCommand.STOMP.equals(command)) {
            authenticate(accessor);
            return message;
        }
        Principal user = accessor.getUser();
        if (user == null && StompCommand.DISCONNECT.equals(command)) {
            return message; // nothing to authorize on the way out; avoid a noisy WARN
        }
        if (user == null) {
            throw reject("Authentication required", null, command);
        }
        if (StompCommand.SUBSCRIBE.equals(command) || StompCommand.SEND.equals(command)) {
            checkNotExpired(accessor, user.getName(), command);
        }
        if (StompCommand.SUBSCRIBE.equals(command)) {
            checkSubscribe(accessor, user.getName());
        } else if (StompCommand.SEND.equals(command)) {
            String destination = accessor.getDestination();
            if (destination == null || !destination.startsWith("/app/")) {
                throw reject("Unknown destination", user.getName(), command);
            }
        }
        return message;
    }

    private void authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7) || header.length() <= 7) {
            throw reject("Authentication required", null, StompCommand.CONNECT);
        }
        try {
            Jwt jwt = jwtDecoder.decode(header.substring(7).trim());
            JwtAuthenticationToken auth = new JwtAuthenticationToken(jwt);
            accessor.setUser(auth);
            Map<String, Object> attrs = accessor.getSessionAttributes();
            if (attrs != null && jwt.getExpiresAt() != null) {
                attrs.put(EXPIRES_AT_ATTR, jwt.getExpiresAt());
            }
            // Registered here (not on SessionConnectedEvent) because the Jwt is already in hand, the entry exists
            // before CONNECTED reaches the client (so before any SUBSCRIBE or MESSAGE), and a rejected CONNECT
            // never gets this far. Removal is on SessionDisconnectEvent (StompSessionRegistry).
            if (accessor.getSessionId() != null && jwt.getExpiresAt() != null) {
                sessionRegistry.register(accessor.getSessionId(), UUID.fromString(auth.getName()), jwt.getExpiresAt());
            }
            log.info("STOMP CONNECT accepted for user {}", auth.getName());
        } catch (JwtException e) {
            throw reject("Invalid or expired token", null, StompCommand.CONNECT);
        }
    }

    private void checkNotExpired(StompHeaderAccessor accessor, String userId, StompCommand command) {
        Map<String, Object> attrs = accessor.getSessionAttributes();
        Object exp = attrs == null ? null : attrs.get(EXPIRES_AT_ATTR);
        if (!(exp instanceof Instant expiresAt)) {
            throw reject("Authentication required", userId, command);
        }
        if (clock.instant().isAfter(expiresAt)) {
            throw reject("Token expired, reconnect with a new token", userId, command);
        }
    }

    private void checkSubscribe(StompHeaderAccessor accessor, String userId) {
        String destination = accessor.getDestination();
        if (USER_ERRORS.equals(destination)) {
            return; // every authenticated user may listen to their own private error queue
        }
        Matcher m = destination == null ? null : ROOM_TOPIC.matcher(destination);
        if (m == null || !m.matches()) {
            throw reject("Unknown destination", userId, StompCommand.SUBSCRIBE);
        }
        boolean member;
        try {
            member = membershipService.isMember(UUID.fromString(m.group(1)), UUID.fromString(userId));
        } catch (IllegalArgumentException e) {
            member = false; // malformed room or user id: treat as not a member
        }
        if (!member) {
            throw reject("You are not a member of this room", userId, StompCommand.SUBSCRIBE);
        }
    }

    private MessagingException reject(String reason, String userId, StompCommand command) {
        log.warn("STOMP {} rejected: {} (user={})", command, reason, userId == null ? "anonymous" : userId);
        return new MessagingException(reason);
    }
}
