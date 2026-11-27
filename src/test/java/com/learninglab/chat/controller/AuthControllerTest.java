package com.learninglab.chat.controller;

import com.learninglab.chat.config.JwtConfig;
import com.learninglab.chat.config.ProblemDetailAccessDeniedHandler;
import com.learninglab.chat.config.ProblemDetailAuthenticationEntryPoint;
import com.learninglab.chat.config.SecurityConfig;
import com.learninglab.chat.dto.TokenResponse;
import com.learninglab.chat.dto.UserResponse;
import com.learninglab.chat.exception.InvalidCredentialsException;
import com.learninglab.chat.service.AuthService;
import com.learninglab.chat.exception.DuplicateUserException;
import com.learninglab.chat.exception.GlobalExceptionHandler;
import com.learninglab.chat.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AuthController.class)
@Import({GlobalExceptionHandler.class, SecurityConfig.class, JwtConfig.class,
        ProblemDetailAuthenticationEntryPoint.class, ProblemDetailAccessDeniedHandler.class})
class AuthControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    UserService userService;

    @MockitoBean
    AuthService authService;

    private static String json(String username, String email, String password) {
        return """
                {"username": %s, "email": %s, "password": %s}
                """.formatted(q(username), q(email), q(password));
    }

    private static String q(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }

    private org.springframework.test.web.servlet.ResultActions register(String body) throws Exception {
        return mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void registersUser() throws Exception {
        UUID id = UUID.randomUUID();
        when(userService.register(any())).thenReturn(new UserResponse(id, "alice", "a@x.com", Instant.now()));

        register(json("alice", "a@x.com", "secret123"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.email").value("a@x.com"))
                .andExpect(jsonPath("$.createdAt").exists())
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void blankUsernameIsRejected() throws Exception {
        register(json("", "a@x.com", "secret123"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.username").exists());
        verify(userService, never()).register(any());
    }

    @Test
    void shortUsernameIsRejected() throws Exception {
        register(json("ab", "a@x.com", "secret123"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.username").exists());
    }

    @Test
    void usernameWithIllegalCharsIsRejected() throws Exception {
        register(json("bad name!", "a@x.com", "secret123"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.username").exists());
    }

    @Test
    void invalidEmailIsRejected() throws Exception {
        register(json("alice", "not-an-email", "secret123"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.email").exists());
    }

    @Test
    void tooLongEmailIsRejected() throws Exception {
        String email = "a".repeat(250) + "@x.com";
        register(json("alice", email, "secret123"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.email").exists());
    }

    @Test
    void shortPasswordIsRejected() throws Exception {
        register(json("alice", "a@x.com", "short"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.password").exists());
    }

    @Test
    void tooLongPasswordIsRejected() throws Exception {
        register(json("alice", "a@x.com", "p".repeat(73)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.password").exists());
    }

    @Test
    void missingFieldsAreRejected() throws Exception {
        register("{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.username").exists())
                .andExpect(jsonPath("$.errors.email").exists())
                .andExpect(jsonPath("$.errors.password").exists());
    }

    @Test
    void duplicateReturns409() throws Exception {
        when(userService.register(any())).thenThrow(new DuplicateUserException("Email is already registered"));

        register(json("alice", "a@x.com", "secret123"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Email is already registered"));
    }

    @Test
    void malformedJsonReturns400() throws Exception {
        register("{ not json")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Malformed JSON request"));
    }

    private org.springframework.test.web.servlet.ResultActions login(String body) throws Exception {
        return mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void loginReturnsToken() throws Exception {
        when(authService.login(any())).thenReturn(new TokenResponse("tok", "Bearer", 3600));

        login("{\"email\":\"a@x.com\",\"password\":\"secret123\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("tok"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600));
    }

    @Test
    void loginInvalidCredentialsReturns401ProblemDetail() throws Exception {
        when(authService.login(any())).thenThrow(new InvalidCredentialsException());

        login("{\"email\":\"a@x.com\",\"password\":\"bad\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.title").value("Unauthorized"))
                .andExpect(jsonPath("$.detail").value("Invalid email or password"));
    }

    @Test
    void loginValidationReturns400() throws Exception {
        login("{\"email\":\"not-an-email\",\"password\":\"\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.email").exists())
                .andExpect(jsonPath("$.errors.password").exists());
        verify(authService, never()).login(any());
    }
}
