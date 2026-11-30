package com.learninglab.chat.exception;

import com.learninglab.chat.dto.WsError;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;

import static org.assertj.core.api.Assertions.assertThat;

class WebSocketExceptionHandlerTest {

    @Test
    void lockTimeoutMapsToBusy() {
        WsError e = new WebSocketExceptionHandler().busy(new CannotAcquireLockException("lock timeout"));
        assertThat(e.type()).isEqualTo("BUSY");
        assertThat(e.detail()).isEqualTo("Room is busy, please retry");
    }
}
