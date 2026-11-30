package com.learninglab.chat.controller;

import com.learninglab.chat.dto.MessagePage;
import com.learninglab.chat.service.MessageService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

// Separate from RoomController (room CRUD + membership): messages are their own resource and service, and
// this mirrors ChatMessageController, the STOMP side of the same domain.
@RestController
@RequestMapping("/api/rooms/{roomId}/messages")
public class MessageController {

    private final MessageService messageService;

    public MessageController(MessageService messageService) {
        this.messageService = messageService;
    }

    @GetMapping
    public MessagePage history(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID roomId,
                               @RequestParam(required = false) @Min(1) Long before,
                               @RequestParam(required = false) @Min(0) Long after,
                               @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        if (before != null && after != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "'before' and 'after' cannot be combined");
        }
        return messageService.history(roomId, UUID.fromString(jwt.getSubject()), before, after, limit);
    }
}
