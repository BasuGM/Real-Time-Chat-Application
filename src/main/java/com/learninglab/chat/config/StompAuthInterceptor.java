package com.learninglab.chat.config;

import com.learninglab.chat.service.MembershipService;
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
    private final MembershipService membershipService;

    public StompAuthInterceptor(JwtDecoder jwtDecoder, MembershipService membershipService) {
        this.jwtDecoder = jwtDecoder;
        this.membershipService = membershipService;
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
            log.info("STOMP CONNECT accepted for user {}", auth.getName());
        } catch (JwtException e) {
            throw reject("Invalid or expired token", null, StompCommand.CONNECT);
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
