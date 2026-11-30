package com.learninglab.chat.service;

import com.learninglab.chat.dto.RegisterRequest;
import com.learninglab.chat.dto.UserResponse;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.DuplicateUserException;
import com.learninglab.chat.exception.UserNotFoundException;
import com.learninglab.chat.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    UserRepository userRepository;

    @Mock
    PasswordEncoder passwordEncoder;

    private UserService service() {
        return new UserService(userRepository, passwordEncoder);
    }

    @Test
    void hashesPassword() {
        when(passwordEncoder.encode("secret123")).thenReturn("$2a$10$hashedvalue");
        when(userRepository.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        UserResponse response = service().register(new RegisterRequest("alice", "a@x.com", "secret123"));

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).saveAndFlush(captor.capture());
        verify(passwordEncoder).encode("secret123");
        assertThat(captor.getValue().getPasswordHash()).isNotEqualTo("secret123").isEqualTo("$2a$10$hashedvalue");
        assertThat(response.username()).isEqualTo("alice");
    }

    @Test
    void normalisesUsernameAndEmail() {
        when(passwordEncoder.encode(any())).thenReturn("hash");
        when(userRepository.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        UserResponse response = service().register(new RegisterRequest(" alice ", "  Alice@Example.COM ", "secret123"));

        assertThat(response.email()).isEqualTo("alice@example.com");
        assertThat(response.username()).isEqualTo("alice");
    }

    @Test
    void usernameConstraintViolationMapsToUsernameMessage() {
        when(passwordEncoder.encode(any())).thenReturn("hash");
        when(userRepository.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException(
                "could not execute statement",
                new RuntimeException("ERROR: duplicate key value violates unique constraint \"uk_users_username_lower\"")));

        assertThatThrownBy(() -> service().register(new RegisterRequest("alice", "a@x.com", "secret123")))
                .isInstanceOf(DuplicateUserException.class)
                .hasMessageContaining("Username");
    }

    @Test
    void emailConstraintViolationMapsToEmailMessage() {
        when(passwordEncoder.encode(any())).thenReturn("hash");
        when(userRepository.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException(
                "could not execute statement",
                new RuntimeException("ERROR: duplicate key value violates unique constraint \"uk_users_email\"")));

        assertThatThrownBy(() -> service().register(new RegisterRequest("alice", "a@x.com", "secret123")))
                .isInstanceOf(DuplicateUserException.class)
                .hasMessageContaining("Email");
    }

    @Test
    void getByIdReturnsUser() {
        UUID id = UUID.randomUUID();
        User user = new User("alice", "a@x.com", "hash");
        ReflectionTestUtils.setField(user, "id", id);
        when(userRepository.findById(id)).thenReturn(Optional.of(user));

        UserResponse response = service().getById(id);

        assertThat(response.id()).isEqualTo(id);
        assertThat(response.username()).isEqualTo("alice");
        assertThat(response.email()).isEqualTo("a@x.com");
    }

    @Test
    void getByIdThrowsWhenMissing() {
        UUID id = UUID.randomUUID();
        when(userRepository.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service().getById(id)).isInstanceOf(UserNotFoundException.class);
    }
}
