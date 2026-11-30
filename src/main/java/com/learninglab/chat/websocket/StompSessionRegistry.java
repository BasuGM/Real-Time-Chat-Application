package com.learninglab.chat.websocket;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Live STOMP sessions: who owns each session and when its token expires. Single-instance, in memory. */
@Component
public class StompSessionRegistry {

    public record SessionInfo(UUID userId, Instant expiresAt) {
    }

    private final ConcurrentHashMap<String, SessionInfo> sessions = new ConcurrentHashMap<>();

    public void register(String sessionId, UUID userId, Instant expiresAt) {
        sessions.put(sessionId, new SessionInfo(userId, expiresAt));
    }

    public void remove(String sessionId) {
        sessions.remove(sessionId);
    }

    public Optional<SessionInfo> find(String sessionId) {
        return Optional.ofNullable(sessions.get(sessionId));
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        remove(event.getSessionId());
    }
}
