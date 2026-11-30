package com.learninglab.chat.integration;

import com.jayway.jsonpath.JsonPath;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.MessageRepository;
import com.learninglab.chat.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChatMessagingIntegrationTest {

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

    record Probe(boolean probe) {
    }

    private static final long TIMEOUT_SECONDS = 5;

    @LocalServerPort
    int port;

    @Autowired ChatRoomRepository roomRepository;
    @Autowired UserRepository userRepository;
    @Autowired MessageRepository messageRepository;
    @Autowired SimpMessagingTemplate messagingTemplate;

    private final HttpClient http = HttpClient.newHttpClient();
    private WebSocketStompClient stompClient;
    private ThreadPoolTaskScheduler scheduler;
    private final List<StompSession> sessions = new ArrayList<>();
    private final Map<StompSession, String> userIds = new java.util.HashMap<>();

    @BeforeEach
    void setUp() {
        clean();
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("test-stomp-");
        scheduler.initialize();
        stompClient = new WebSocketStompClient(new StandardWebSocketClient());
        stompClient.setTaskScheduler(scheduler); // needed for receipts
        stompClient.setMessageConverter(new JacksonJsonMessageConverter());
    }

    @AfterEach
    void tearDown() {
        sessions.forEach(s -> {
            if (s.isConnected()) {
                s.disconnect();
            }
        });
        stompClient.stop();
        scheduler.shutdown();
        clean();
    }

    private void clean() {
        messageRepository.deleteAll();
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

    private void join(String roomId, String token) throws Exception {
        rest("POST", "/api/rooms/" + roomId + "/join", token, null);
    }

    // ---- STOMP helpers ----

    private static class Handler extends StompSessionHandlerAdapter {
        final CountDownLatch connected = new CountDownLatch(1);
        final BlockingQueue<String> failures = new LinkedBlockingQueue<>();

        @Override
        public void afterConnected(StompSession session, StompHeaders connectedHeaders) {
            connected.countDown();
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            failures.add("ERROR:" + headers.getFirst("message"));
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            failures.add("TRANSPORT_ERROR:" + exception.getClass().getSimpleName());
        }
    }

    private StompSession connect(String token) throws Exception {
        Handler handler = new Handler();
        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization", "Bearer " + token);
        StompSession s = stompClient.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(),
                connectHeaders, handler).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertThat(handler.connected.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
        sessions.add(s);
        userIds.put(s, JsonPath.read(rest("GET", "/api/users/me", token, null), "$.id"));
        return s;
    }

    /**
     * Subscribes and returns only once the subscription is live. The simple broker sends no RECEIPT frames, so we
     * publish marker payloads server-side until one arrives (probes are filtered out of the returned queue).
     * Waiting is latch-based, never Thread.sleep.
     */
    private BlockingQueue<Map<String, Object>> subscribe(StompSession session, String destination) throws Exception {
        BlockingQueue<Map<String, Object>> received = new LinkedBlockingQueue<>();
        CountDownLatch live = new CountDownLatch(1);
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders h) {
                return Map.class;
            }

            @Override
            @SuppressWarnings("unchecked")
            public void handleFrame(StompHeaders h, Object payload) {
                Map<String, Object> m = (Map<String, Object>) payload;
                if (m.containsKey("probe")) {
                    live.countDown();
                } else {
                    received.add(m);
                }
            }
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (live.getCount() > 0 && System.nanoTime() < deadline) {
            if (destination.startsWith("/user")) {
                messagingTemplate.convertAndSendToUser(userIds.get(session), destination.substring("/user".length()),
                        new Probe(true));
            } else {
                messagingTemplate.convertAndSend(destination, new Probe(true));
            }
            live.await(100, TimeUnit.MILLISECONDS);
        }
        assertThat(live.getCount()).as("subscription live: " + destination).isZero();
        return received;
    }

    private void send(StompSession session, String roomId, String content) {
        session.send("/app/chat/" + roomId, Map.of("content", content));
    }

    private Map<String, Object> next(BlockingQueue<Map<String, Object>> q) throws InterruptedException {
        Map<String, Object> m = q.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertThat(m).as("expected a frame within %ss", TIMEOUT_SECONDS).isNotNull();
        return m;
    }

    private void assertNothing(BlockingQueue<Map<String, Object>> q) throws InterruptedException {
        assertThat(q.poll(1, TimeUnit.SECONDS)).isNull();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    // ---- tests ----

    @Test
    void messageIsPersistedAndBroadcastToAllMembers() throws Exception {
        String ta = tokenFor("alice"), tb = tokenFor("bob");
        String roomId = createRoom(ta);
        join(roomId, tb);
        StompSession a = connect(ta), b = connect(tb);
        var qa = subscribe(a, "/topic/rooms/" + roomId);
        var qb = subscribe(b, "/topic/rooms/" + roomId);

        send(b, roomId, "hello");

        Map<String, Object> ma = next(qa), mb = next(qb);
        System.out.println("BROADCAST EXAMPLE: " + ma);
        assertThat(ma).isEqualTo(mb);
        assertThat(ma.get("id")).isNotNull();
        assertThat(((Number) ma.get("seq")).longValue()).isPositive();
        assertThat(ma.get("roomId")).isEqualTo(roomId);
        assertThat(map(ma.get("sender"))).containsEntry("username", "bob");
        assertThat(ma.get("content")).isEqualTo("hello");
        // Instants must be ISO-8601 strings, not epoch numbers.
        assertThat(ma.get("createdAt")).isInstanceOf(String.class);
        assertThat(Instant.parse((String) ma.get("createdAt"))).isNotNull();

        assertThat(messageRepository.count()).isEqualTo(1);
        assertThat(messageRepository.findById(UUID.fromString((String) ma.get("id")))).isPresent();
    }

    @Test
    void nonMemberGetsPrivateForbiddenErrorAndStaysConnected() throws Exception {
        String ta = tokenFor("alice"), tc = tokenFor("carol");
        String roomId = createRoom(ta);
        StompSession a = connect(ta), c = connect(tc);
        var roomA = subscribe(a, "/topic/rooms/" + roomId);
        var errorsA = subscribe(a, "/user/queue/errors");
        var errorsC = subscribe(c, "/user/queue/errors");

        send(c, roomId, "let me in");

        Map<String, Object> err = next(errorsC);
        System.out.println("ERROR EXAMPLE: " + err);
        assertThat(err).containsEntry("type", "FORBIDDEN");
        assertThat(err.get("detail")).isEqualTo("You are not a member of this room");
        assertThat(c.isConnected()).isTrue();
        assertThat(messageRepository.count()).isZero();
        assertNothing(roomA);
        assertNothing(errorsA);
    }

    @Test
    void unknownRoomGivesNotFoundError() throws Exception {
        String tc = tokenFor("carol");
        StompSession c = connect(tc);
        var errorsC = subscribe(c, "/user/queue/errors");

        send(c, UUID.randomUUID().toString(), "hi");

        assertThat(next(errorsC)).containsEntry("type", "NOT_FOUND");
        assertThat(c.isConnected()).isTrue();
    }

    @Test
    void invalidContentGivesPrivateValidationErrorsAndConnectionSurvives() throws Exception {
        String ta = tokenFor("alice"), tb = tokenFor("bob");
        String roomId = createRoom(ta);
        join(roomId, tb);
        StompSession a = connect(ta), b = connect(tb);
        var roomA = subscribe(a, "/topic/rooms/" + roomId);
        var errorsA = subscribe(a, "/user/queue/errors");
        var roomB = subscribe(b, "/topic/rooms/" + roomId);
        var errorsB = subscribe(b, "/user/queue/errors");

        send(b, roomId, "   ");
        Map<String, Object> blank = next(errorsB);
        System.out.println("VALIDATION ERROR EXAMPLE: " + blank);
        assertThat(blank).containsEntry("type", "VALIDATION");
        assertThat((String) blank.get("detail")).contains("content");

        send(b, roomId, "x".repeat(2001));
        assertThat(next(errorsB)).containsEntry("type", "VALIDATION");

        assertThat(b.isConnected()).isTrue();
        assertThat(messageRepository.count()).isZero();

        send(b, roomId, "still here");
        assertThat(next(roomA)).containsEntry("content", "still here");
        assertThat(next(roomB)).containsEntry("content", "still here");

        // Errors are private: A never saw B's errors.
        assertNothing(errorsA);
    }

    @Test
    void joinAndLeaveEventsAreBroadcastOnceAndOnlyOnRealChanges() throws Exception {
        String ta = tokenFor("alice"), tb = tokenFor("bob");
        String roomId = createRoom(ta);
        StompSession a = connect(ta);
        var events = subscribe(a, "/topic/rooms/" + roomId + "/events");

        join(roomId, tb);
        Map<String, Object> joined = next(events);
        System.out.println("EVENT EXAMPLE: " + joined);
        assertThat(joined).containsEntry("type", "JOINED").containsEntry("roomId", roomId);
        assertThat(map(joined.get("user"))).containsEntry("username", "bob");
        assertThat(Instant.parse((String) joined.get("at"))).isNotNull();
        assertNothing(events); // exactly once

        join(roomId, tb); // repeat join: no event
        assertNothing(events);

        rest("DELETE", "/api/rooms/" + roomId + "/members/me", tb, null);
        Map<String, Object> left = next(events);
        assertThat(left).containsEntry("type", "LEFT");
        assertThat(map(left.get("user"))).containsEntry("username", "bob");

        rest("DELETE", "/api/rooms/" + roomId + "/members/me", tb, null); // non-member leave: no event
        assertNothing(events);
    }

    @Test
    void rapidMessagesFromOneSessionArriveInOrderWithIncreasingSeq() throws Exception {
        String ta = tokenFor("alice"), tb = tokenFor("bob");
        String roomId = createRoom(ta);
        join(roomId, tb);
        StompSession a = connect(ta), b = connect(tb);
        var qa = subscribe(a, "/topic/rooms/" + roomId);

        int n = 50;
        for (int i = 0; i < n; i++) {
            send(b, roomId, "m" + i);
        }

        long lastSeq = -1;
        for (int i = 0; i < n; i++) {
            Map<String, Object> m = next(qa);
            assertThat(m.get("content")).as("position %d", i).isEqualTo("m" + i);
            long seq = ((Number) m.get("seq")).longValue();
            assertThat(seq).as("seq at position %d", i).isGreaterThan(lastSeq);
            lastSeq = seq;
        }
        assertThat(messageRepository.count()).isEqualTo(n);
    }
}
