package com.learninglab.chat.websocket;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StompSessionRegistryTest {

    @Test
    void registerFindRemove() {
        StompSessionRegistry registry = new StompSessionRegistry();
        UUID user = UUID.randomUUID();
        Instant exp = Instant.parse("2026-01-01T00:00:00Z");

        registry.register("s1", user, exp);
        assertThat(registry.find("s1")).contains(new StompSessionRegistry.SessionInfo(user, exp));
        assertThat(registry.find("other")).isEmpty();

        registry.remove("s1");
        assertThat(registry.find("s1")).isEmpty();
    }
}
