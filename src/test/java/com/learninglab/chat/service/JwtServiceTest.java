package com.learninglab.chat.service;

import com.learninglab.chat.config.JwtConfig;
import com.learninglab.chat.config.JwtProperties;
import com.learninglab.chat.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    static final String SECRET = "unit-test-secret-0123456789-abcdefghij";
    static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private final JwtConfig config = new JwtConfig();
    private final JwtProperties props = new JwtProperties(SECRET, Duration.ofHours(1), "chat-app");

    private JwtService service(JwtProperties p, Clock clock) {
        return new JwtService(config.jwtEncoder(p), p, clock);
    }

    private User user(UUID id) {
        User u = new User("alice", "a@x.com", "hash");
        ReflectionTestUtils.setField(u, "id", id);
        return u;
    }

    @Test
    void issuesDecodableTokenWithExpectedClaims() {
        UUID id = UUID.randomUUID();
        // Decoder validates exp against the real clock, so issue relative to "now" for this test.
        Clock clock = Clock.fixed(Instant.now().minusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS), ZoneOffset.UTC);
        String token = service(props, clock).issue(user(id));

        Jwt jwt = config.jwtDecoder(props).decode(token);
        assertThat(jwt.getSubject()).isEqualTo(id.toString());
        assertThat(jwt.getClaimAsString("username")).isEqualTo("alice");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("chat-app");
        assertThat(jwt.getIssuedAt()).isEqualTo(clock.instant());
        assertThat(jwt.getExpiresAt()).isEqualTo(clock.instant().plus(Duration.ofHours(1)));
        assertThat(jwt.getHeaders().get("alg")).isEqualTo("HS256");
    }

    @Test
    void tokenSignedWithDifferentSecretFailsToDecode() {
        JwtProperties other = new JwtProperties("a-completely-different-secret-0123456789", Duration.ofHours(1), "chat-app");
        String token = service(other, Clock.fixed(Instant.now(), ZoneOffset.UTC)).issue(user(UUID.randomUUID()));

        JwtDecoder decoder = config.jwtDecoder(props);
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(BadJwtException.class);
    }

    @Test
    void expiredTokenFailsToDecode() {
        Clock past = Clock.fixed(NOW, ZoneOffset.UTC); // 2026-01-01, ttl 1h -> long expired
        String token = service(props, past).issue(user(UUID.randomUUID()));

        JwtDecoder decoder = config.jwtDecoder(props);
        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(BadJwtException.class)
                .hasMessageContaining("expired");
    }
}
