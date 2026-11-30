package com.learninglab.chat.integration;

import com.learninglab.chat.entity.ChatRoom;
import com.learninglab.chat.entity.RoomMember;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.MessageRepository;
import com.learninglab.chat.repository.RoomMemberRepository;
import com.learninglab.chat.repository.UserRepository;
import com.learninglab.chat.service.MessageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Per-room serialization of MessageService.send via SELECT ... FOR UPDATE on the room row.
 * Each "sender" runs inside an outer TransactionTemplate that holds the transaction (and so the lock) open for
 * HOLD_MS after send(), standing in for slow work between insert and commit: that widens the window in which an
 * unlocked implementation would let a later seq commit first.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RoomLockIntegrationTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16")
            .withCommand("postgres", "-c", "track_commit_timestamp=on");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    private static final int SENDERS = 10;
    private static final long HOLD_MS = 200;

    @LocalServerPort int port;
    @Autowired MessageService messageService;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository userRepository;
    @Autowired ChatRoomRepository roomRepository;
    @Autowired RoomMemberRepository memberRepository;
    @Autowired MessageRepository messageRepository;

    private final List<User> users = new ArrayList<>();

    @BeforeEach
    void setUp() {
        clean();
        for (int i = 0; i < SENDERS; i++) {
            users.add(userRepository.save(new User("u" + i, "u" + i + "@example.com", "x")));
        }
    }

    @AfterEach
    void tearDown() {
        clean();
    }

    private void clean() {
        users.clear();
        messageRepository.deleteAll();
        roomRepository.deleteAll();
        userRepository.deleteAll();
    }

    private ChatRoom roomWithAllMembers() {
        ChatRoom room = roomRepository.save(new ChatRoom("room-" + UUID.randomUUID(), users.get(0)));
        users.forEach(u -> memberRepository.save(new RoomMember(room, u)));
        return room;
    }

    private void sendHolding(UUID roomId, User sender, String content, long holdMs) {
        tx.executeWithoutResult(s -> {
            messageService.send(roomId, sender.getId(), content);
            try {
                Thread.sleep(holdMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** Runs one task per (room, user) pair concurrently from a common start; returns wall time in ms. */
    private long runConcurrently(List<UUID> roomIds, long holdMs) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(SENDERS);
        CountDownLatch ready = new CountDownLatch(SENDERS), go = new CountDownLatch(1);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < SENDERS; i++) {
            final int idx = i;
            fs.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                sendHolding(roomIds.get(idx), users.get(idx), "m" + idx, holdMs);
                return null;
            }));
        }
        ready.await();
        long t0 = System.nanoTime();
        go.countDown();
        for (Future<?> f : fs) {
            f.get(30, TimeUnit.SECONDS);
        }
        long ms = Duration.ofNanos(System.nanoTime() - t0).toMillis();
        pool.shutdown();
        return ms;
    }

    @Test
    void sameRoomSendersSerialize_seqOrderEqualsCommitOrder() throws Exception {
        ChatRoom room = roomWithAllMembers();
        long ms = runConcurrently(java.util.Collections.nCopies(SENDERS, room.getId()), HOLD_MS);

        // pg_xact_commit_timestamp(xmin) = when the inserting transaction committed (needs track_commit_timestamp=on).
        List<Long> seqsByCommit = jdbc.queryForList(
                "SELECT seq FROM messages WHERE room_id = ? ORDER BY pg_xact_commit_timestamp(xmin), seq",
                Long.class, room.getId());
        List<java.time.Instant> commitTimes = jdbc.queryForList(
                "SELECT pg_xact_commit_timestamp(xmin) FROM messages WHERE room_id = ? ORDER BY seq",
                java.sql.Timestamp.class, room.getId()).stream().map(java.sql.Timestamp::toInstant).toList();

        assertThat(seqsByCommit).hasSize(SENDERS).isSorted();
        assertThat(commitTimes).isSorted();
        assertThat(commitTimes.stream().distinct().count()).as("strictly increasing commit times").isEqualTo(SENDERS);
        // Each holder keeps the lock HOLD_MS, so 10 senders must take roughly 10 x HOLD_MS.
        assertThat(ms).as("same-room wall time").isGreaterThanOrEqualTo(SENDERS * HOLD_MS - 100);
        System.out.println("TIMING same-room x" + SENDERS + ": " + ms + " ms");
    }

    @Test
    void differentRoomSendersDoNotBlockEachOther() throws Exception {
        List<UUID> rooms = new ArrayList<>();
        for (int i = 0; i < SENDERS; i++) {
            ChatRoom r = roomRepository.save(new ChatRoom("room-" + UUID.randomUUID(), users.get(i)));
            memberRepository.save(new RoomMember(r, users.get(i)));
            rooms.add(r.getId());
        }
        long ms = runConcurrently(rooms, HOLD_MS);

        // Serialized would be >= 2000 ms; in parallel it is about one hold plus overhead.
        assertThat(ms).as("different-room wall time").isLessThan(SENDERS * HOLD_MS / 2);
        System.out.println("TIMING different-rooms x" + SENDERS + ": " + ms + " ms");
    }

    @Test
    void lockWaitTimesOutAsPessimisticLockingFailure() throws Exception {
        ChatRoom room = roomWithAllMembers();
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            messageService.send(room.getId(), users.get(0).getId(), "holder");
            held.countDown();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        assertThat(held.await(10, TimeUnit.SECONDS)).isTrue();

        long t0 = System.nanoTime();
        assertThatThrownBy(() -> messageService.send(room.getId(), users.get(1).getId(), "blocked"))
                .isInstanceOf(PessimisticLockingFailureException.class);
        long ms = Duration.ofNanos(System.nanoTime() - t0).toMillis();
        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(ms).as("waited for the 3 s lock timeout").isBetween(2500L, 6000L);
        assertThat(messageRepository.count()).isEqualTo(1);
        System.out.println("TIMING lock timeout surfaced after " + ms + " ms");
    }

    @Test
    @SuppressWarnings("unchecked")
    void healthIsPublicAndUp() throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(200);
        // Actuator also lists the configured probe groups next to status, so assert the status field itself.
        assertThat((String) com.jayway.jsonpath.JsonPath.read(r.body(), "$.status")).isEqualTo("UP");
        assertThat((java.util.Map<String, Object>) com.jayway.jsonpath.JsonPath.read(r.body(), "$")).doesNotContainKey("components");
    }
}
