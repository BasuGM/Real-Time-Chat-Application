package com.learninglab.chat.controller;

import com.learninglab.chat.config.JwtConfig;
import com.learninglab.chat.config.ProblemDetailAccessDeniedHandler;
import com.learninglab.chat.config.ProblemDetailAuthenticationEntryPoint;
import com.learninglab.chat.config.SecurityConfig;
import com.learninglab.chat.dto.CreateRoomRequest;
import com.learninglab.chat.dto.MemberResponse;
import com.learninglab.chat.dto.PagedResponse;
import com.learninglab.chat.dto.RoomResponse;
import com.learninglab.chat.dto.UserSummary;
import com.learninglab.chat.exception.DuplicateRoomException;
import com.learninglab.chat.exception.GlobalExceptionHandler;
import com.learninglab.chat.exception.NotRoomMemberException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.service.MembershipService;
import com.learninglab.chat.service.RoomService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RoomController.class)
@Import({GlobalExceptionHandler.class, SecurityConfig.class, JwtConfig.class,
        ProblemDetailAuthenticationEntryPoint.class, ProblemDetailAccessDeniedHandler.class})
class RoomControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    RoomService roomService;

    @MockitoBean
    MembershipService membershipService;

    private final UUID userId = UUID.randomUUID();

    private RequestPostProcessor auth() {
        return jwt().jwt(j -> j.subject(userId.toString()));
    }

    private RoomResponse room(UUID id, String name) {
        return new RoomResponse(id, name, new UserSummary(userId, "alice"), Instant.parse("2026-01-01T00:00:00Z"));
    }

    private org.springframework.test.web.servlet.ResultActions create(String name) throws Exception {
        return mockMvc.perform(post("/api/rooms").with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\"}"));
    }

    @Test
    void createReturns201WithLocationAndBody() throws Exception {
        UUID roomId = UUID.randomUUID();
        when(roomService.create(eq(userId), any(CreateRoomRequest.class))).thenReturn(room(roomId, "General"));

        create("General")
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/rooms/" + roomId))
                .andExpect(jsonPath("$.id").value(roomId.toString()))
                .andExpect(jsonPath("$.name").value("General"))
                .andExpect(jsonPath("$.createdBy.id").value(userId.toString()))
                .andExpect(jsonPath("$.createdBy.username").value("alice"))
                .andExpect(jsonPath("$.createdBy.email").doesNotExist())
                .andExpect(jsonPath("$.createdAt").value("2026-01-01T00:00:00Z"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "ab", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void createWithInvalidNameReturns400(String name) throws Exception {
        create(name)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Validation failed"))
                .andExpect(jsonPath("$.errors.name").exists());
        verifyNoInteractions(roomService);
    }

    @Test
    void createDuplicateReturns409() throws Exception {
        when(roomService.create(eq(userId), any())).thenThrow(new DuplicateRoomException());

        create("General")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Room name already exists"));
    }

    @Test
    void getByIdReturnsRoom() throws Exception {
        UUID id = UUID.randomUUID();
        when(roomService.getById(id)).thenReturn(room(id, "General"));

        mockMvc.perform(get("/api/rooms/" + id).with(auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("General"));
    }

    @Test
    void getByIdNotFoundReturns404() throws Exception {
        UUID id = UUID.randomUUID();
        when(roomService.getById(id)).thenThrow(new RoomNotFoundException());

        mockMvc.perform(get("/api/rooms/" + id).with(auth()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Room not found"));
    }

    @Test
    void getByNonUuidReturns400ProblemDetail() throws Exception {
        mockMvc.perform(get("/api/rooms/not-a-uuid").with(auth()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.title").value("Bad Request"));
    }

    @Test
    void withoutTokenReturns401() throws Exception {
        mockMvc.perform(get("/api/rooms")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/rooms").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"General\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listReturnsPagedResponseShape() throws Exception {
        UUID id = UUID.randomUUID();
        when(roomService.list(any())).thenReturn(new PagedResponse<>(List.of(room(id, "General")), 0, 20, 1, 1));

        mockMvc.perform(get("/api/rooms").with(auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(id.toString()))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.pageable").doesNotExist());
    }

    @Test
    void joinReturns204() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(post("/api/rooms/" + id + "/join").with(auth()))
                .andExpect(status().isNoContent());
        verify(membershipService).join(id, userId);
    }

    @Test
    void leaveReturns204() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(delete("/api/rooms/" + id + "/members/me").with(auth()))
                .andExpect(status().isNoContent());
        verify(membershipService).leave(id, userId);
    }

    @Test
    void membersReturnsListShape() throws Exception {
        UUID id = UUID.randomUUID();
        when(membershipService.listMembers(id, userId)).thenReturn(
                List.of(new MemberResponse(userId, "alice", Instant.parse("2026-01-01T00:00:00Z"))));

        mockMvc.perform(get("/api/rooms/" + id + "/members").with(auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(userId.toString()))
                .andExpect(jsonPath("$[0].username").value("alice"))
                .andExpect(jsonPath("$[0].joinedAt").value("2026-01-01T00:00:00Z"));
    }

    @Test
    void membersByNonMemberReturns403() throws Exception {
        UUID id = UUID.randomUUID();
        when(membershipService.listMembers(id, userId)).thenThrow(new NotRoomMemberException());

        mockMvc.perform(get("/api/rooms/" + id + "/members").with(auth()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("You are not a member of this room"));
    }

    @Test
    void membershipEndpointsOnMissingRoomReturn404() throws Exception {
        UUID id = UUID.randomUUID();
        when(membershipService.join(id, userId)).thenThrow(new RoomNotFoundException());
        when(membershipService.leave(id, userId)).thenThrow(new RoomNotFoundException());
        when(membershipService.listMembers(id, userId)).thenThrow(new RoomNotFoundException());

        mockMvc.perform(post("/api/rooms/" + id + "/join").with(auth())).andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/rooms/" + id + "/members/me").with(auth())).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/rooms/" + id + "/members").with(auth())).andExpect(status().isNotFound());
    }

    @Test
    void membershipEndpointsWithoutTokenReturn401() throws Exception {
        UUID id = UUID.randomUUID();
        mockMvc.perform(post("/api/rooms/" + id + "/join")).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/rooms/" + id + "/members/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/rooms/" + id + "/members")).andExpect(status().isUnauthorized());
        verifyNoInteractions(membershipService);
    }
}
