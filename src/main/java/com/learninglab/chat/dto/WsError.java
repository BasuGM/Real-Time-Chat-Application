package com.learninglab.chat.dto;

/** Private error delivered to the sender on /user/queue/errors. type: VALIDATION | FORBIDDEN | NOT_FOUND | INTERNAL. */
public record WsError(String type, String detail) {
}
