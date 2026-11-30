package com.learninglab.chat.integration;

import com.jayway.jsonpath.JsonPath;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.MessageRepository;
import com.learninglab.chat.repository.UserRepository;
import com.learninglab.chat.config.JwtProperties;
import com.learninglab.chat.websocket.RoomMembershipCache;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReconnectAndOrderingIntegrationTest {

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
    @Autowired JwtEncoder jwtEncoder;
    @Autowired JwtProperties jwtProperties;
    @Autowired RoomMembershipCache membershipCache;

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

    // ---- extra helpers ----

    private String userId(String token) throws Exception {
        return JsonPath.read(rest("GET", "/api/users/me", token, null), "$.id");
    }

    private void leave(String roomId, String token) throws Exception {
        rest("DELETE", "/api/rooms/" + roomId + "/members/me", token, null);
    }

    private long seq(Map<String, Object> m) {
        return ((Number) m.get("seq")).longValue();
    }

    private List<Map<String, Object>> fetchAfter(String roomId, String token, long after) throws Exception {
        return JsonPath.read(rest("GET", "/api/rooms/" + roomId + "/messages?after=" + after, token, null), "$.messages");
    }

    // ---- tests ----

    @Test
    void creatorIsInCacheOnFirstUseWithoutAnyEvent() throws Exception {
        String ta = tokenFor("alice");
        String roomId = createRoom(ta);
        // Room creation publishes no membership event, so nothing is cached yet; the lazy load must include the creator.
        assertThat(membershipCache.isCached(UUID.fromString(roomId))).isFalse();
        assertThat(membershipCache.isMember(UUID.fromString(roomId), UUID.fromString(userId(ta)))).isTrue();
        assertThat(membershipCache.isCached(UUID.fromString(roomId))).isTrue();
    }

    @Test
    void unknownPathGives404WithoutFrameworkInternals() throws Exception {
        String ta = tokenFor("alice");
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/nope"))
                .header("Authorization", "Bearer " + ta).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(404);
        assertThat((String) JsonPath.read(r.body(), "$.detail")).isEqualTo("Resource not found");
    }

    @Test
    void staleSubscriptionIsCutOffOnLeaveAndRestoredOnRejoin() throws Exception {
        String ta = tokenFor("alice"), tb = tokenFor("bob");
        String roomId = createRoom(ta);
        join(roomId, tb);
        StompSession a = connect(ta), b = connect(tb);
        var qa = subscribe(a, "/topic/rooms/" + roomId);
        var qb = subscribe(b, "/topic/rooms/" + roomId);

        leave(roomId, tb); // B stays subscribed; the AFTER_COMMIT cache update runs before this response returns
        send(a, roomId, "after bob left");
        assertThat(next(qa)).containsEntry("content", "after bob left");
        assertNothing(qb);

        join(roomId, tb); // no resubscribe
        send(a, roomId, "after bob rejoined");
        assertThat(next(qa)).containsEntry("content", "after bob rejoined");
        assertThat(next(qb)).containsEntry("content", "after bob rejoined");
    }

    @Test
    void leavingUserDoesNotReceiveTheirOwnLeftEvent() throws Exception {
        String ta = tokenFor("alice"), tb = tokenFor("bob");
        String roomId = createRoom(ta);
        join(roomId, tb);
        StompSession a = connect(ta), b = connect(tb);
        var eventsA = subscribe(a, "/topic/rooms/" + roomId + "/events");
        var eventsB = subscribe(b, "/topic/rooms/" + roomId + "/events");

        leave(roomId, tb); // cache listener (@Order 0) removes bob before the broadcaster (@Order 1) publishes LEFT

        Map<String, Object> left = next(eventsA);
        assertThat(left).containsEntry("type", "LEFT");
        assertThat(map(left.get("user"))).containsEntry("username", "bob");
        assertNothing(eventsB);
    }

    @Test
    void listenerWithExpiredTokenReceivesNothingMoreWhileOthersDo() throws Exception {
        String ta = tokenFor("alice"), tb = tokenFor("bob");
        String roomId = createRoom(ta);
        join(roomId, tb);
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(5);
        String shortLived = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().issuer(jwtProperties.issuer()).subject(userId(tb)).issuedAt(now).expiresAt(exp).build()))
                .getTokenValue();
        StompSession a = connect(ta), b = connect(shortLived);
        var qa = subscribe(a, "/topic/rooms/" + roomId);
        var qb = subscribe(b, "/topic/rooms/" + roomId);

        send(a, roomId, "before expiry");
        assertThat(next(qa)).containsEntry("content", "before expiry");
        assertThat(next(qb)).containsEntry("content", "before expiry");

        while (Instant.now().isBefore(exp.plusMillis(50))) { // poll the clock, not a fixed sleep
            Thread.onSpinWait();
        }
        send(a, roomId, "after expiry");
        assertThat(next(qa)).containsEntry("content", "after expiry");
        assertNothing(qb);
    }

    @Test
    void reconnectGapFillSubscribeFirstThenFetchAfterLastSeq() throws Exception {
        String ta = tokenFor("alice"), tb = tokenFor("bob");
        String roomId = createRoom(ta);
        join(roomId, tb);
        StompSession a = connect(ta), b = connect(tb);
        var qa = subscribe(a, "/topic/rooms/" + roomId);
        var qb = subscribe(b, "/topic/rooms/" + roomId);

        send(a, roomId, "m0");
        next(qa);
        long lastSeq = seq(next(qb));
        b.disconnect();

        for (int i = 1; i <= 3; i++) {
            send(a, roomId, "m" + i);
            next(qa); // received by A => persisted
        }

        StompSession b2 = connect(tb);
        var qb2 = subscribe(b2, "/topic/rooms/" + roomId); // subscribe FIRST...
        List<Map<String, Object>> fetched = fetchAfter(roomId, tb, lastSeq); // ...then fetch
        assertThat(fetched).extracting(m -> m.get("content")).containsExactly("m1", "m2", "m3");
        List<Long> fetchedSeqs = fetched.stream().map(this::seq).toList();
        assertThat(fetchedSeqs).isSorted().allMatch(s -> s > lastSeq);
        assertNothing(qb2); // offline messages are not replayed live

        // A message published after the subscribe is seen live; merging by seq yields no duplicates and no gap.
        send(a, roomId, "m4");
        Map<String, Object> live = next(qb2);
        Set<Long> merged = new HashSet<>(fetchedSeqs);
        assertThat(merged.add(seq(live))).as("live message is not a duplicate of a fetched one").isTrue();
        assertThat(merged).hasSize(4);
        assertThat(seq(live)).isGreaterThan(fetchedSeqs.get(2));
    }

    @Test
    void multiSenderOrdering() throws Exception {
        final int senders = 5, perSender = 20, receivers = 3, total = senders * perSender;
        List<String> senderTokens = new ArrayList<>(), receiverTokens = new ArrayList<>();
        for (int i = 0; i < senders; i++) {
            senderTokens.add(tokenFor("sender" + i));
        }
        for (int i = 0; i < receivers; i++) {
            receiverTokens.add(tokenFor("receiver" + i));
        }
        String roomId = createRoom(senderTokens.get(0));
        senderTokens.stream().skip(1).forEach(t -> { try { join(roomId, t); } catch (Exception e) { throw new RuntimeException(e); } });
        for (String t : receiverTokens) {
            join(roomId, t);
        }
        List<StompSession> senderSessions = new ArrayList<>();
        for (String t : senderTokens) {
            senderSessions.add(connect(t));
        }
        List<BlockingQueue<Map<String, Object>>> queues = new ArrayList<>();
        for (String t : receiverTokens) {
            queues.add(subscribe(connect(t), "/topic/rooms/" + roomId));
        }

        ExecutorService pool = Executors.newFixedThreadPool(senders);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < senders; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                start.await();
                for (int j = 0; j < perSender; j++) {
                    send(senderSessions.get(idx), roomId, "s" + idx + "-" + j);
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(TIMEOUT_SECONDS * 4, TimeUnit.SECONDS);
        }
        pool.shutdown();

        List<List<Map<String, Object>>> arrivals = new ArrayList<>();
        for (BlockingQueue<Map<String, Object>> q : queues) {
            List<Map<String, Object>> got = new ArrayList<>();
            while (got.size() < total) {
                Map<String, Object> m = q.poll(TIMEOUT_SECONDS * 4, TimeUnit.SECONDS);
                assertThat(m).as("receiver got %s of %s messages", got.size(), total).isNotNull();
                got.add(m);
            }
            assertThat(q.poll(500, TimeUnit.MILLISECONDS)).as("no extra/duplicate delivery").isNull();
            arrivals.add(got);
        }

        List<List<Long>> sorted = new ArrayList<>();
        for (int r = 0; r < receivers; r++) {
            List<Long> arrival = arrivals.get(r).stream().map(this::seq).toList();
            assertThat(new HashSet<>(arrival)).as("receiver %s: unique seqs", r).hasSize(total);
            List<Long> s = arrival.stream().sorted().toList();
            sorted.add(s);
            long inversions = 0;
            for (int i = 1; i < arrival.size(); i++) {
                if (arrival.get(i) < arrival.get(i - 1)) {
                    inversions++;
                }
            }
            System.out.println("ARRIVAL ORDER receiver" + r + ": count=" + arrival.size()
                    + " arrivalMatchedSeqOrder=" + arrival.equals(s) + " descents=" + inversions);
        }
        assertThat(sorted.get(1)).isEqualTo(sorted.get(0));
        assertThat(sorted.get(2)).isEqualTo(sorted.get(0));

        List<Map<String, Object>> history = JsonPath.read(
                rest("GET", "/api/rooms/" + roomId + "/messages?limit=100", receiverTokens.get(0), null), "$.messages");
        assertThat(history.stream().map(this::seq).toList()).isEqualTo(sorted.get(0));
        assertThat(arrivals.get(0).stream().sorted(Comparator.comparingLong(this::seq)).map(m -> m.get("id")).toList())
                .isEqualTo(history.stream().map(m -> m.get("id")).toList());
    }
}
