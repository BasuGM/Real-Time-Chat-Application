package com.learninglab.chat.integration;

import com.jayway.jsonpath.JsonPath;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.UserRepository;
import com.learninglab.chat.service.JwtService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
class RoomIntegrationTest {

    // Shared across the JVM: started once, reaped by Ryuk on exit.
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
    EntityManagerFactory entityManagerFactory;

    @BeforeEach
    @AfterEach
    void clean() {
        roomRepository.deleteAll();
        userRepository.deleteAll();
    }

    private String tokenFor(String username) {
        User user = userRepository.save(new User(username, username + "@example.com", "x"));
        return jwtService.issue(user);
    }

    private ResultActions createRoom(String token, String name) throws Exception {
        return mockMvc.perform(post("/api/rooms").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"));
    }

    private ResultActions list(String token, String query) throws Exception {
        return mockMvc.perform(get("/api/rooms" + query).header("Authorization", "Bearer " + token));
    }

    @Test
    void createThenGetById() throws Exception {
        String token = tokenFor("alice");

        String json = createRoom(token, "  General ")
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.name").value("General"))
                .andExpect(jsonPath("$.createdBy.username").value("alice"))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(json, "$.id");

        mockMvc.perform(get("/api/rooms/" + id).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.name").value("General"))
                .andExpect(jsonPath("$.createdBy.username").value("alice"))
                .andExpect(jsonPath("$.createdAt").exists());
    }

    @Test
    void duplicateNameIgnoringCaseReturns409() throws Exception {
        String token = tokenFor("alice");
        createRoom(token, "General").andExpect(status().isCreated());

        createRoom(token, "general")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Room name already exists"));
        assertThat(roomRepository.count()).isEqualTo(1);
    }

    @Test
    void unknownRoomReturns404() throws Exception {
        String token = tokenFor("alice");

        mockMvc.perform(get("/api/rooms/" + java.util.UUID.randomUUID()).header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void listReturnsNewestFirstAndRespectsPaging() throws Exception {
        String token = tokenFor("alice");
        for (String name : new String[]{"room-1", "room-2", "room-3"}) {
            createRoom(token, name).andExpect(status().isCreated());
            Thread.sleep(5);
        }

        list(token, "?page=0&size=2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].name").value("room-3"))
                .andExpect(jsonPath("$.content[1].name").value("room-2"))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2));
        list(token, "?page=1&size=2")
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].name").value("room-1"));
    }

    @Test
    void sizeAboveMaxIsCappedAt100() throws Exception {
        String token = tokenFor("alice");
        createRoom(token, "room-1").andExpect(status().isCreated());

        list(token, "?size=500").andExpect(status().isOk()).andExpect(jsonPath("$.size").value(100));
    }

    @Test
    void listingRoomsFromManyCreatorsDoesNotTriggerNPlusOne() throws Exception {
        String viewer = null;
        for (int i = 1; i <= 5; i++) {
            String token = tokenFor("user" + i);
            viewer = token;
            createRoom(token, "room-" + i).andExpect(status().isCreated());
        }

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        list(viewer, "").andExpect(status().isOk()).andExpect(jsonPath("$.content.length()").value(5));

        // 1 select (rooms JOIN users); a count query is only issued when the page is full.
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(2);
    }
}
