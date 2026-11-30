package com.learninglab.chat.exception;

import com.learninglab.chat.dto.WsError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.support.MethodArgumentNotValidException;
import org.springframework.messaging.simp.annotation.SendToUser;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.ControllerAdvice;

import java.util.stream.Collectors;

/**
 * Turns exceptions thrown from @MessageMapping methods into a private WsError on the sender's
 * /user/queue/errors. The connection stays open (unlike interceptor rejections, which are fatal).
 */
@ControllerAdvice
public class WebSocketExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(WebSocketExceptionHandler.class);
    private static final String ERRORS = "/queue/errors";

    @MessageExceptionHandler(MethodArgumentNotValidException.class)
    @SendToUser(destinations = ERRORS, broadcast = false)
    public WsError validation(MethodArgumentNotValidException e) {
        String detail = e.getBindingResult().getAllErrors().stream()
                .map(err -> (err instanceof FieldError fe ? fe.getField() + ": " : "") + err.getDefaultMessage())
                .sorted()
                .collect(Collectors.joining("; "));
        return new WsError("VALIDATION", detail);
    }

    @MessageExceptionHandler(NotRoomMemberException.class)
    @SendToUser(destinations = ERRORS, broadcast = false)
    public WsError forbidden(NotRoomMemberException e) {
        return new WsError("FORBIDDEN", e.getMessage());
    }

    @MessageExceptionHandler(RoomNotFoundException.class)
    @SendToUser(destinations = ERRORS, broadcast = false)
    public WsError notFound(RoomNotFoundException e) {
        return new WsError("NOT_FOUND", e.getMessage());
    }

    // Lock wait timeout / deadlock on the room row (see ChatRoomRepository.findByIdForUpdate): retryable.
    @MessageExceptionHandler(PessimisticLockingFailureException.class)
    @SendToUser(destinations = ERRORS, broadcast = false)
    public WsError busy(PessimisticLockingFailureException e) {
        log.warn("Room busy, send rejected: {}", e.getMessage());
        return new WsError("BUSY", "Room is busy, please retry");
    }

    @MessageExceptionHandler(Exception.class)
    @SendToUser(destinations = ERRORS, broadcast = false)
    public WsError internal(Exception e) {
        log.error("Unhandled exception in STOMP message handler", e);
        return new WsError("INTERNAL", "Internal error");
    }
}
