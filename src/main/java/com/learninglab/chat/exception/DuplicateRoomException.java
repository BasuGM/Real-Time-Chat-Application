package com.learninglab.chat.exception;

public class DuplicateRoomException extends RuntimeException {

    public DuplicateRoomException() {
        super("Room name already exists");
    }
}
