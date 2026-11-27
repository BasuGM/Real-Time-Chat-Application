package com.learninglab.chat.integration;

import org.springframework.security.oauth2.jwt.JwtDecoder;
import com.learninglab.chat.repository.UserRepository;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AuthIntegrationTest {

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
    JwtDecoder jwtDecoder;

    @Autowired
    UserRepository userRepository;

    @BeforeEach
    void clean() {
        userRepository.deleteAll();
    }

    private ResultActions register(String username, String email, String password) throws Exception {
        String body = """
                {"username":"%s","email":"%s","password":"%s"}""".formatted(username, email, password);
        return mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void registerPersistsRowWithBcryptHash() throws Exception {
        register("alice", "Alice@Example.com", "secret123")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("alice@example.com"))
                .andExpect(jsonPath("$.password").doesNotExist());

        var users = userRepository.findAll();
        assertThat(users).hasSize(1);
        assertThat(users.get(0).getPasswordHash()).startsWith("$2").isNotEqualTo("secret123");
        assertThat(users.get(0).getCreatedAt()).isNotNull();
    }

    @Test
    void duplicateEmailInDifferentCaseReturns409() throws Exception {
        register("alice", "alice@example.com", "secret123").andExpect(status().isCreated());

        register("bob", "ALICE@Example.COM", "secret123")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Email is already registered"));
        assertThat(userRepository.count()).isEqualTo(1);
    }

    @Test
    void duplicateUsernameReturns409() throws Exception {
        register("alice", "alice@example.com", "secret123").andExpect(status().isCreated());

        register("alice", "other@example.com", "secret123")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Username is already taken"));
        assertThat(userRepository.count()).isEqualTo(1);
    }

    private ResultActions login(String email, String password) throws Exception {
        String body = """
                {"email":"%s","password":"%s"}""".formatted(email, password);
        return mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void loginWithMixedCaseEmailReturnsTokenForRegisteredUser() throws Exception {
        register("alice", "alice@example.com", "secret123").andExpect(status().isCreated());

        String json = login("ALICE@Example.com", "secret123")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andReturn().getResponse().getContentAsString();
        String token = com.jayway.jsonpath.JsonPath.read(json, "$.accessToken");

        var jwt = jwtDecoder.decode(token);
        assertThat(jwt.getSubject()).isEqualTo(userRepository.findAll().get(0).getId().toString());
        assertThat(jwt.getClaimAsString("username")).isEqualTo("alice");
    }

    @Test
    void loginWithWrongPasswordReturns401() throws Exception {
        register("alice", "alice@example.com", "secret123").andExpect(status().isCreated());

        login("alice@example.com", "wrong-password")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid email or password"));
        login("nobody@example.com", "secret123")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid email or password"));
    }

    @Test
    void protectedPathWithoutTokenReturns401() throws Exception {
        mockMvc.perform(get("/api/anything-protected")).andExpect(status().isUnauthorized());
    }

    @Test
    void registerStaysPublic() throws Exception {
        register("bob", "bob@example.com", "secret123").andExpect(status().isCreated());
    }
}
