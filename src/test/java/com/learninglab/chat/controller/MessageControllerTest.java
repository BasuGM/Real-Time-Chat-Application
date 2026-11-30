package com.learninglab.chat.controller;

import com.learninglab.chat.config.JwtConfig;
import com.learninglab.chat.config.ProblemDetailAccessDeniedHandler;
import com.learninglab.chat.config.ProblemDetailAuthenticationEntryPoint;
import com.learninglab.chat.config.SecurityConfig;
import com.learninglab.chat.dto.ChatMessageResponse;
import com.learninglab.chat.dto.MessagePage;
import com.learninglab.chat.dto.UserSummary;
import com.learninglab.chat.exception.GlobalExceptionHandler;
import com.learninglab.chat.exception.NotRoomMemberException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.service.MessageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MessageController.class)
@Import({GlobalExceptionHandler.class, SecurityConfig.class, JwtConfig.class,
        ProblemDetailAuthenticationEntryPoint.class, ProblemDetailAccessDeniedHandler.class})
class MessageControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean MessageService messageService;

    private final UUID userId = UUID.randomUUID();
    private final UUID roomId = UUID.randomUUID();
    private final String url = "/api/rooms/" + roomId + "/messages";

    private RequestPostProcessor auth() {
        return jwt().jwt(j -> j.subject(userId.toString()));
    }

    private ChatMessageResponse msg(long seq) {
        return new ChatMessageResponse(UUID.randomUUID(), seq, roomId, new UserSummary(userId, "alice"),
                "hi " + seq, Instant.parse("2026-01-01T00:00:00Z"));
    }

    @Test
    void returnsPageShapeAndDefaultsLimitTo50() throws Exception {
        when(messageService.history(roomId, userId, null, 50))
                .thenReturn(new MessagePage(List.of(msg(4), msg(5)), 4L, true));

        mockMvc.perform(get(url).with(auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].seq").value(4))
                .andExpect(jsonPath("$.messages[0].sender.username").value("alice"))
                .andExpect(jsonPath("$.messages[0].roomId").value(roomId.toString()))
                .andExpect(jsonPath("$.nextBefore").value(4))
                .andExpect(jsonPath("$.hasMore").value(true));
    }

    @Test
    void passesBeforeAndLimitThrough() throws Exception {
        when(messageService.history(roomId, userId, 10L, 5)).thenReturn(new MessagePage(List.of(), null, false));

        mockMvc.perform(get(url + "?before=10&limit=5").with(auth()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages").isEmpty())
                .andExpect(jsonPath("$.nextBefore").doesNotExist())
                .andExpect(jsonPath("$.hasMore").value(false));
        verify(messageService).history(roomId, userId, 10L, 5);
    }

    @ParameterizedTest
    @CsvSource({"limit=0,limit", "limit=101,limit", "before=0,before", "before=abc,before", "limit=abc,limit"})
    void invalidParamsReturn400NamingTheParameter(String query, String param) throws Exception {
        mockMvc.perform(get(url + "?" + query).with(auth()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors." + param).exists());
        verifyNoInteractions(messageService);
    }

    @Test
    void nonMemberReturns403() throws Exception {
        when(messageService.history(any(), any(), any(), anyInt())).thenThrow(new NotRoomMemberException());

        mockMvc.perform(get(url).with(auth())).andExpect(status().isForbidden());
    }

    @Test
    void missingRoomReturns404() throws Exception {
        when(messageService.history(any(), any(), any(), anyInt())).thenThrow(new RoomNotFoundException());

        mockMvc.perform(get(url).with(auth())).andExpect(status().isNotFound());
    }

    @Test
    void withoutTokenReturns401() throws Exception {
        mockMvc.perform(get(url)).andExpect(status().isUnauthorized());
        verifyNoInteractions(messageService);
    }
}
