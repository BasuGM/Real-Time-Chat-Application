package com.learninglab.chat.integration;

import com.jayway.jsonpath.JsonPath;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.MessageRepository;
import com.learninglab.chat.repository.UserRepository;
import com.learninglab.chat.service.MessageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MessageHistoryIntegrationTest {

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

    @LocalServerPort int port;
    @Autowired ChatRoomRepository roomRepository;
    @Autowired UserRepository userRepository;
    @Autowired MessageRepository messageRepository;
    @Autowired MessageService messageService;

    private final HttpClient http = HttpClient.newHttpClient();
    private String token;
    private UUID userId;
    private String roomId;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        rest("POST", "/api/auth/register", null,
                "{\"username\":\"alice\",\"email\":\"alice@example.com\",\"password\":\"password123\"}");
        token = JsonPath.read(rest("POST", "/api/auth/login", null,
                "{\"email\":\"alice@example.com\",\"password\":\"password123\"}"), "$.accessToken");
        userId = UUID.fromString(JsonPath.read(rest("GET", "/api/users/me", token, null), "$.id"));
        roomId = JsonPath.read(rest("POST", "/api/rooms", token, "{\"name\":\"history-room\"}"), "$.id"); // creator joins
    }

    @AfterEach
    void tearDown() {
        clean();
    }

    private void clean() {
        messageRepository.deleteAll();
        roomRepository.deleteAll();
        userRepository.deleteAll();
    }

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

    private void send(int count, String prefix) {
        for (int i = 1; i <= count; i++) {
            messageService.send(UUID.fromString(roomId), userId, prefix + i);
        }
    }

    private String page(Long before, int limit) throws Exception {
        String q = "?limit=" + limit + (before == null ? "" : "&before=" + before);
        return rest("GET", "/api/rooms/" + roomId + "/messages" + q, token, null);
    }

    private List<Long> seqs(String json) {
        List<Number> raw = JsonPath.read(json, "$.messages[*].seq");
        return raw.stream().map(Number::longValue).toList();
    }

    private Long nextBefore(String json) {
        Number n = JsonPath.read(json, "$.nextBefore");
        return n == null ? null : n.longValue();
    }

    @Test
    void pagesThrough120MessagesWithNoGapsOrDuplicates() throws Exception {
        send(120, "m");

        String p1 = page(null, 50);
        String p2 = page(nextBefore(p1), 50);
        String p3 = page(nextBefore(p2), 50);

        assertThat(seqs(p1)).hasSize(50);
        assertThat(seqs(p2)).hasSize(50);
        assertThat(seqs(p3)).hasSize(20);
        assertThat((Boolean) JsonPath.read(p1, "$.hasMore")).isTrue();
        assertThat((Boolean) JsonPath.read(p2, "$.hasMore")).isTrue();
        assertThat((Boolean) JsonPath.read(p3, "$.hasMore")).isFalse();

        for (String p : List.of(p1, p2, p3)) {
            assertThat(seqs(p)).isSorted(); // ascending inside a page
            assertThat(nextBefore(p)).isEqualTo(seqs(p).get(0)); // cursor = oldest seq in page
        }
        // pages descend: every seq of an older page is below every seq of the newer one
        assertThat(seqs(p2).get(49)).isLessThan(seqs(p1).get(0));
        assertThat(seqs(p3).get(19)).isLessThan(seqs(p2).get(0));

        List<Long> all = new ArrayList<>(seqs(p3));
        all.addAll(seqs(p2));
        all.addAll(seqs(p1));
        assertThat(all).hasSize(120).doesNotHaveDuplicates().isSorted();
        // the room's seqs are consecutive here (single room, identity values), so "no gaps" is checkable
        assertThat(all.get(119) - all.get(0)).isEqualTo(119L);
        assertThat(JsonPath.<String>read(p1, "$.messages[49].content")).isEqualTo("m120");
        assertThat(JsonPath.<String>read(p1, "$.messages[0].sender.username")).isEqualTo("alice");
    }

    /**
     * Cursor stability. After page 1 (the newest 50), 5 new messages arrive; page 2 uses page 1's nextBefore.
     * Keyset: "seq < cursor" is anchored to a fixed message, so inserts at the newest end cannot shift it:
     * page 2 holds neither page-1 messages nor the 5 new ones.
     * OFFSET pagination (OFFSET 50 LIMIT 50 ORDER BY seq DESC) would count from the NEW head, so the 5 new rows
     * push everything down by 5: page 2 would start with the 5 oldest messages of page 1 again (duplicates)
     * and the client would see them twice.
     */
    @Test
    void cursorIsStableWhenNewMessagesArriveBetweenPages() throws Exception {
        send(120, "m");
        String p1 = page(null, 50);
        List<Long> page1 = seqs(p1);

        send(5, "new");
        String p2 = page(nextBefore(p1), 50);
        List<Long> page2 = seqs(p2);

        assertThat(page2).hasSize(50);
        assertThat(page2).doesNotContainAnyElementsOf(page1);
        assertThat(page2.get(49)).isLessThan(page1.get(0));
        List<String> contents = JsonPath.read(p2, "$.messages[*].content");
        assertThat(contents).noneMatch(c -> c.startsWith("new"));
        assertThat(page2.get(49) + 1).isEqualTo(page1.get(0)); // contiguous: nothing skipped either
    }

    @Test
    void emptyRoomReturnsEmptyPage() throws Exception {
        String p = page(null, 50);
        assertThat(seqs(p)).isEmpty();
        assertThat((Object) JsonPath.read(p, "$.nextBefore")).isNull();
        assertThat((Boolean) JsonPath.read(p, "$.hasMore")).isFalse();
    }
}
