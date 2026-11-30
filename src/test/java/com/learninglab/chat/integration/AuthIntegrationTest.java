package com.learninglab.chat.integration;

import org.springframework.security.oauth2.jwt.JwtDecoder;
import com.learninglab.chat.config.JwtConfig;
import com.learninglab.chat.config.JwtProperties;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.repository.UserRepository;
import com.learninglab.chat.service.JwtService;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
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
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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

    @Test
    void duplicateUsernameInDifferentCaseReturns409AndKeepsOriginalCasing() throws Exception {
        register("Alice_1", "alice@example.com", "secret123").andExpect(status().isCreated())
                .andExpect(jsonPath("$.username").value("Alice_1"));

        register("alice_1", "other@example.com", "secret123")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Username is already taken"));
        assertThat(userRepository.count()).isEqualTo(1);
        assertThat(userRepository.findAll().get(0).getUsername()).isEqualTo("Alice_1");
    }

    @Test
    void unknownPathReturns404ProblemJson() throws Exception {
        mockMvc.perform(get("/api/does-not-exist")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void wrongMethodReturns405ProblemJson() throws Exception {
        mockMvc.perform(get("/api/auth/login")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(405));
    }

    @Test
    void wrongContentTypeReturns415ProblemJson() throws Exception {
        mockMvc.perform(post("/api/auth/register").contentType(MediaType.TEXT_PLAIN).content("hello"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(415));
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

    // ---- Milestone 3: token validation on GET /api/users/me ----

    @Autowired
    JwtProperties jwtProperties;

    private String registerAndLogin() throws Exception {
        register("alice", "alice@example.com", "secret123").andExpect(status().isCreated());
        String json = login("alice@example.com", "secret123").andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(json, "$.accessToken");
    }

    private ResultActions me(String token) throws Exception {
        var req = get("/api/users/me");
        if (token != null) {
            req = req.header("Authorization", "Bearer " + token);
        }
        return mockMvc.perform(req);
    }

    private ResultActions assertInvalidToken(ResultActions result) throws Exception {
        return result.andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", containsString("invalid_token")))
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Invalid or expired token"));
    }

    private String tokenWith(String secret, String issuer, Clock clock) {
        JwtProperties props = new JwtProperties(secret, jwtProperties.ttl(), issuer);
        User user = new User("alice", "alice@example.com", "x");
        ReflectionTestUtils.setField(user, "id", userRepository.findAll().get(0).getId());
        return new JwtService(new JwtConfig().jwtEncoder(props), props, clock).issue(user);
    }

    @Test
    void meWithValidTokenReturnsCurrentUser() throws Exception {
        String token = registerAndLogin();

        me(token).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(userRepository.findAll().get(0).getId().toString()))
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.email").value("alice@example.com"));
    }

    @Test
    void meWithoutTokenReturns401() throws Exception {
        me(null).andExpect(status().isUnauthorized())
                .andExpect(header().exists("WWW-Authenticate"))
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.detail").value("Authentication required"));
    }

    @Test
    void meWithTamperedPayloadReturns401() throws Exception {
        String token = registerAndLogin();
        String[] parts = token.split("\\.");
        char c = parts[1].charAt(10);
        parts[1] = parts[1].substring(0, 10) + (c == 'A' ? 'B' : 'A') + parts[1].substring(11);

        assertInvalidToken(me(String.join(".", parts)));
    }

    @Test
    void meWithTokenSignedByOtherSecretReturns401() throws Exception {
        registerAndLogin();
        String token = tokenWith("a-completely-different-secret-0123456789", jwtProperties.issuer(), Clock.systemUTC());

        assertInvalidToken(me(token));
    }

    @Test
    void meWithWrongIssuerReturns401() throws Exception {
        registerAndLogin();
        String token = tokenWith(jwtProperties.secret(), "someone-else", Clock.systemUTC());

        assertInvalidToken(me(token));
    }

    @Test
    void meWithExpiredTokenReturns401() throws Exception {
        registerAndLogin();
        Clock past = Clock.fixed(Instant.now().minus(Duration.ofDays(1)), ZoneOffset.UTC);
        String token = tokenWith(jwtProperties.secret(), jwtProperties.issuer(), past);

        assertInvalidToken(me(token));
    }
}
