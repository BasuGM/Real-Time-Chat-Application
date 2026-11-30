package com.learninglab.chat.controller;

import com.learninglab.chat.dto.ChatMessageResponse;
import com.learninglab.chat.dto.SendMessageRequest;
import com.learninglab.chat.service.MessageService;
import jakarta.validation.Valid;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.handler.annotation.SendTo;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.util.UUID;

@Controller
public class ChatMessageController {

    private final MessageService messageService;

    public ChatMessageController(MessageService messageService) {
        this.messageService = messageService;
    }

    @MessageMapping("/chat/{roomId}")
    @SendTo("/topic/rooms/{roomId}")
    public ChatMessageResponse send(@DestinationVariable UUID roomId, @Valid @Payload SendMessageRequest req,
                                    Principal principal) {
        return messageService.send(roomId, UUID.fromString(principal.getName()), req.content());
    }
}
