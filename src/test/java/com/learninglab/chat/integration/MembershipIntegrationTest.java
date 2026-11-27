package com.learninglab.chat.integration;

import com.jayway.jsonpath.JsonPath;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.UserRepository;
import com.learninglab.chat.service.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MembershipIntegrationTest {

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

    @Autowired
    MockMvc mockMvc;

    @Autowired
    UserRepository userRepository;

    @Autowired
    ChatRoomRepository roomRepository;

    @Autowired
    JwtService jwtService;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        roomRepository.deleteAll();
        userRepository.deleteAll();
    }

    private record Account(UUID id, String token) {
    }

    private Account account(String username) {
        User user = userRepository.save(new User(username, username + "@example.com", "x"));
        return new Account(user.getId(), jwtService.issue(user));
    }

    private String auth(Account a) {
        return "Bearer " + a.token();
    }

    private String createRoom(Account a, String name) throws Exception {
        String json = mockMvc.perform(post("/api/rooms").header("Authorization", auth(a))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$.id");
    }

    private ResultActions join(Account a, String roomId) throws Exception {
        return mockMvc.perform(post("/api/rooms/" + roomId + "/join").header("Authorization", auth(a)));
    }

    private ResultActions members(Account a, String roomId) throws Exception {
        return mockMvc.perform(get("/api/rooms/" + roomId + "/members").header("Authorization", auth(a)));
    }

    private int rowCount(String roomId) {
        return jdbc.queryForObject("select count(*) from room_members where room_id = ?::uuid",
                Integer.class, roomId);
    }

    @Test
    void creatorIsAutomaticallyAMember() throws Exception {
        Account alice = account("alice");
        String roomId = createRoom(alice, "General");

        members(alice, roomId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(alice.id().toString()))
                .andExpect(jsonPath("$[0].username").value("alice"))
                .andExpect(jsonPath("$[0].joinedAt").exists());
    }

    @Test
    void joiningTwiceIsIdempotent() throws Exception {
        Account alice = account("alice");
        Account bob = account("bob");
        String roomId = createRoom(alice, "General");

        join(bob, roomId).andExpect(status().isNoContent());
        join(bob, roomId).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select count(*) from room_members where room_id = ?::uuid and user_id = ?",
                Integer.class, roomId, bob.id())).isEqualTo(1);
        members(bob, roomId).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void leaveThenMembersIsForbiddenAndLeaveIsIdempotent() throws Exception {
        Account alice = account("alice");
        Account bob = account("bob");
        String roomId = createRoom(alice, "General");
        join(bob, roomId).andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/rooms/" + roomId + "/members/me").header("Authorization", auth(bob)))
                .andExpect(status().isNoContent());
        members(bob, roomId).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("You are not a member of this room"));
        // Leaving again (not a member) is still 204.
        mockMvc.perform(delete("/api/rooms/" + roomId + "/members/me").header("Authorization", auth(bob)))
                .andExpect(status().isNoContent());
    }

    @Test
    void missingRoomReturns404() throws Exception {
        Account alice = account("alice");
        String missing = UUID.randomUUID().toString();

        join(alice, missing).andExpect(status().isNotFound());
        members(alice, missing).andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/rooms/" + missing + "/members/me").header("Authorization", auth(alice)))
                .andExpect(status().isNotFound());
    }

    @Test
    void duplicateRoomNameLeavesNoOrphanMembership() throws Exception {
        Account alice = account("alice");
        Account bob = account("bob");
        String roomId = createRoom(alice, "General");

        mockMvc.perform(post("/api/rooms").header("Authorization", auth(bob))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"general\"}"))
                .andExpect(status().isConflict());

        assertThat(roomRepository.count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from room_members", Integer.class)).isEqualTo(1);
        assertThat(rowCount(roomId)).isEqualTo(1);
    }

    @Test
    void concurrentJoinsAreSafeAndIdempotent() throws Exception {
        Account alice = account("alice");
        String roomId = createRoom(alice, "General");

        // 20 simultaneous joins by the same user: all 204, exactly one row.
        Account bob = account("bob");
        List<Integer> statuses = runConcurrently(20, i -> join(bob, roomId).andReturn().getResponse().getStatus());
        assertThat(statuses).hasSize(20).containsOnly(204);
        assertThat(rowCount(roomId)).isEqualTo(2); // creator + bob

    }

    @Test
    void tenDistinctUsersJoiningConcurrentlyGiveElevenMembers() throws Exception {
        Account alice = account("alice");
        String roomId = createRoom(alice, "General");
        List<Account> users = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            users.add(account("user" + i));
        }

        List<Integer> statuses = runConcurrently(10, i -> join(users.get(i), roomId).andReturn().getResponse().getStatus());

        assertThat(statuses).containsOnly(204);
        assertThat(rowCount(roomId)).isEqualTo(11);
        members(alice, roomId).andExpect(jsonPath("$.length()").value(11));
    }

    @FunctionalInterface
    interface Task {
        int run(int index) throws Exception;
    }

    /** Runs {@code threads} tasks released together by a start gate; propagates any exception. */
    private List<Integer> runConcurrently(int threads, Task task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.run(index);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Integer> results = new ArrayList<>();
            for (Future<Integer> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS)); // rethrows any task exception
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
