package com.learninglab.chat.integration;

import com.jayway.jsonpath.JsonPath;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebSocketIntegrationTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    record TestPayload(String text) {
    }

    private static final long TIMEOUT_SECONDS = 5;

    @LocalServerPort
    int port;

    @Autowired
    SimpMessagingTemplate messagingTemplate;
    @Autowired
    ChatRoomRepository roomRepository;
    @Autowired
    UserRepository userRepository;
    @Autowired
    JwtEncoder jwtEncoder;
    @Autowired
    com.learninglab.chat.config.JwtProperties jwtProperties;

    private final HttpClient http = HttpClient.newHttpClient();
    private WebSocketStompClient stompClient;

    @BeforeEach
    void setUp() {
        clean();
        stompClient = new WebSocketStompClient(new StandardWebSocketClient());
        stompClient.setMessageConverter(new JacksonJsonMessageConverter());
    }

    @AfterEach
    void tearDown() {
        stompClient.stop();
        clean();
    }

    private void clean() {
        roomRepository.deleteAll();
        userRepository.deleteAll();
    }

    // ---- REST helpers ----

    private String rest(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as("%s %s -> %s", method, path, r.body()).isBetween(200, 299);
        return r.body();
    }

    /** Registers + logs in a user over REST, returns the access token. */
    private String tokenFor(String name) throws Exception {
        rest("POST", "/api/auth/register", null,
                "{\"username\":\"%s\",\"email\":\"%s@example.com\",\"password\":\"password123\"}".formatted(name, name));
        String json = rest("POST", "/api/auth/login", null,
                "{\"email\":\"%s@example.com\",\"password\":\"password123\"}".formatted(name));
        return JsonPath.read(json, "$.accessToken");
    }

    private String createRoom(String token) throws Exception {
        return JsonPath.read(rest("POST", "/api/rooms", token, "{\"name\":\"room-" + UUID.randomUUID() + "\"}"), "$.id");
    }

    // ---- STOMP helpers ----

    /** Records everything that happens on a session so tests can await it without sleeping. */
    private static class Recorder extends StompSessionHandlerAdapter {
        final BlockingQueue<String> events = new LinkedBlockingQueue<>();

        @Override
        public void afterConnected(StompSession session, StompHeaders connectedHeaders) {
            events.add("CONNECTED");
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            events.add("ERROR:" + headers.getFirst("message"));
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            events.add("TRANSPORT_ERROR:" + exception.getClass().getSimpleName());
        }

        String next() throws InterruptedException {
            return events.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private StompSession connect(Recorder recorder, String token) {
        StompHeaders connectHeaders = new StompHeaders();
        if (token != null) {
            connectHeaders.add("Authorization", "Bearer " + token);
        }
        return stompClient.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(),
                connectHeaders, recorder).exceptionally(t -> null).join();
    }

    private BlockingQueue<Map<String, Object>> subscribe(StompSession session, String destination) {
        BlockingQueue<Map<String, Object>> received = new LinkedBlockingQueue<>();
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return Map.class;
            }

            @Override
            @SuppressWarnings("unchecked")
            public void handleFrame(StompHeaders headers, Object payload) {
                received.add((Map<String, Object>) payload);
            }
        });
        return received;
    }

    private StompSession connectOk(String token) throws Exception {
        Recorder rec = new Recorder();
        StompSession s = connect(rec, token);
        assertThat(rec.next()).isEqualTo("CONNECTED");
        return s;
    }

    // ---- tests ----

    @Test
    void connectWithValidTokenSucceeds() throws Exception {
        String token = tokenFor("alice");
        StompSession session = connectOk(token);
        assertThat(session.isConnected()).isTrue();
        session.disconnect();
    }

    @Test
    void connectWithoutTokenFails() throws Exception {
        Recorder rec = new Recorder();
        connect(rec, null);
        String first = rec.next();
        assertThat(first).isNotNull().doesNotStartWith("CONNECTED");
        assertThat(first).contains("Authentication required");
    }

    @Test
    void connectWithGarbageTokenFails() throws Exception {
        Recorder rec = new Recorder();
        connect(rec, "garbage");
        String first = rec.next();
        assertThat(first).isNotNull().doesNotStartWith("CONNECTED");
        assertThat(first).contains("Invalid or expired token");
    }

    @Test
    void memberReceivesBroadcastOnRoomTopic() throws Exception {
        String a = tokenFor("alice");
        String roomId = createRoom(a);
        StompSession session = connectOk(a);

        BlockingQueue<Map<String, Object>> received = subscribe(session, "/topic/rooms/" + roomId);
        // SUBSCRIBE is async; keep re-sending until the subscription is live (no sleep).
        Map<String, Object> msg = awaitBroadcast("/topic/rooms/" + roomId, received);

        assertThat(msg).containsEntry("text", "hello");
        session.disconnect();
    }

    @Test
    void memberCanSubscribeToEventsTopic() throws Exception {
        String a = tokenFor("alice");
        String roomId = createRoom(a);
        StompSession session = connectOk(a);

        BlockingQueue<Map<String, Object>> received = subscribe(session, "/topic/rooms/" + roomId + "/events");
        Map<String, Object> msg = awaitBroadcast("/topic/rooms/" + roomId + "/events", received);

        assertThat(msg).containsEntry("text", "hello");
        session.disconnect();
    }

    @Test
    void nonMemberSubscribeIsRejectedUntilTheyJoin() throws Exception {
        String a = tokenFor("alice");
        String b = tokenFor("bob");
        String roomId = createRoom(a);
        String destination = "/topic/rooms/" + roomId;

        // B is not a member: SUBSCRIBE is rejected with an ERROR frame.
        Recorder recB = new Recorder();
        StompSession sessionB = connect(recB, b);
        assertThat(recB.next()).isEqualTo("CONNECTED");
        BlockingQueue<Map<String, Object>> never = subscribe(sessionB, destination);
        assertThat(recB.next()).isEqualTo("ERROR:You are not a member of this room");
        assertThat(never).isEmpty();
        // Observed behaviour: the server sends the ERROR frame and then closes the whole WebSocket.
        assertThat(recB.next()).isEqualTo("TRANSPORT_ERROR:ConnectionLostException");
        assertThat(sessionB.isConnected()).isFalse();

        // B joins via REST, reconnects, subscribes and now receives broadcasts.
        rest("POST", "/api/rooms/" + roomId + "/join", b, null);
        StompSession sessionB2 = connectOk(b);
        BlockingQueue<Map<String, Object>> received = subscribe(sessionB2, destination);
        assertThat(awaitBroadcast(destination, received)).containsEntry("text", "hello");
        sessionB2.disconnect();
    }

    @Test
    void sendAfterTokenExpiryGetsErrorFrameAndSessionCloses() throws Exception {
        String longLived = tokenFor("alice");
        String userId = JsonPath.read(rest("GET", "/api/users/me", longLived, null), "$.id");
        String roomId = createRoom(longLived);

        Instant now = Instant.now();
        String shortLived = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().issuer(jwtProperties.issuer()).subject(userId).issuedAt(now).expiresAt(now.plusSeconds(3)).build()))
                .getTokenValue();

        Recorder rec = new Recorder();
        StompSession session = connect(rec, shortLived);
        assertThat(rec.next()).isEqualTo("CONNECTED");

        // Before expiry a SEND is accepted: the session stays up.
        session.send("/app/chat/" + roomId, Map.of("content", "before"));

        // Wait for the token to expire, then keep sending until the server rejects the frame.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        String event = null;
        while (System.nanoTime() < deadline && session.isConnected()) {
            try {
                session.send("/app/chat/" + roomId, Map.of("content", "after"));
            } catch (Exception closed) {
                break;
            }
            event = rec.events.poll(500, TimeUnit.MILLISECONDS);
            if (event != null) {
                break;
            }
        }
        assertThat(event).isEqualTo("ERROR:Token expired, reconnect with a new token");
        assertThat(rec.next()).isEqualTo("TRANSPORT_ERROR:ConnectionLostException");
        assertThat(session.isConnected()).isFalse();
    }

    /**
     * Publishes via SimpMessagingTemplate until the (asynchronous) subscription delivers it,
     * bounded by TIMEOUT_SECONDS. Uses queue polling for waiting, never Thread.sleep.
     */
    private Map<String, Object> awaitBroadcast(String destination, BlockingQueue<Map<String, Object>> received)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            messagingTemplate.convertAndSend(destination, new TestPayload("hello"));
            Map<String, Object> msg = received.poll(200, TimeUnit.MILLISECONDS);
            if (msg != null) {
                return msg;
            }
        }
        throw new AssertionError("No broadcast received on " + destination + " within " + TIMEOUT_SECONDS + "s");
    }
}
