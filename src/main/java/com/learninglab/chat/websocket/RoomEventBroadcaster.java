package com.learninglab.chat.websocket;

import com.learninglab.chat.dto.RoomEventResponse;
import com.learninglab.chat.dto.UserSummary;
import com.learninglab.chat.event.RoomMembershipChanged;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Broadcasts join/leave events only after the membership change has committed (never for a rolled-back one). */
@Component
public class RoomEventBroadcaster {

    private final SimpMessagingTemplate messagingTemplate;

    public RoomEventBroadcaster(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    @Order(1) // cache updates before the LEFT event is broadcast
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMembershipChanged(RoomMembershipChanged e) {
        messagingTemplate.convertAndSend("/topic/rooms/" + e.roomId() + "/events",
                new RoomEventResponse(e.type().name(), e.roomId(), new UserSummary(e.userId(), e.username()), e.at()));
    }
}
