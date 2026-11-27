package com.learninglab.chat.service;

import com.learninglab.chat.dto.LoginRequest;
import com.learninglab.chat.dto.TokenResponse;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.InvalidCredentialsException;
import com.learninglab.chat.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock UserRepository userRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock JwtService jwtService;

    private AuthService service() {
        return new AuthService(userRepository, passwordEncoder, jwtService);
    }

    @Test
    void successReturnsToken() {
        User user = new User("alice", "a@x.com", "hash");
        when(userRepository.findByEmail("a@x.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", "hash")).thenReturn(true);
        when(jwtService.issue(user)).thenReturn("tok");
        when(jwtService.ttlSeconds()).thenReturn(3600L);

        TokenResponse r = service().login(new LoginRequest("  A@X.com ", "secret123"));

        assertThat(r.accessToken()).isEqualTo("tok");
        assertThat(r.tokenType()).isEqualTo("Bearer");
        assertThat(r.expiresIn()).isEqualTo(3600L);
    }

    @Test
    void unknownEmailStillHashesAndThrows() {
        when(userRepository.findByEmail("nobody@x.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service().login(new LoginRequest("nobody@x.com", "secret123")))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid email or password");
        verify(passwordEncoder, times(1)).matches("secret123", AuthService.DUMMY_HASH);
        verify(jwtService, never()).issue(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void wrongPasswordThrowsSameException() {
        User user = new User("alice", "a@x.com", "hash");
        when(userRepository.findByEmail("a@x.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("wrong", "hash")).thenReturn(false);

        assertThatThrownBy(() -> service().login(new LoginRequest("a@x.com", "wrong")))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid email or password");
        verify(jwtService, never()).issue(org.mockito.ArgumentMatchers.any());
    }
}
