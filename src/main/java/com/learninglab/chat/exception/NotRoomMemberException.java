package com.learninglab.chat.exception;

public class NotRoomMemberException extends RuntimeException {

    public NotRoomMemberException() {
        super("You are not a member of this room");
    }
}
