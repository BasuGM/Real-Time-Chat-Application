package com.learninglab.chat.service;

import com.learninglab.chat.dto.RegisterRequest;
import com.learninglab.chat.dto.UserResponse;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.DuplicateUserException;
import com.learninglab.chat.exception.UserNotFoundException;
import com.learninglab.chat.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.UUID;

@Service
public class UserService {

    private static final String USERNAME_CONSTRAINT = "uk_users_username_lower";
    private static final String EMAIL_CONSTRAINT = "uk_users_email";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    // Deliberately NOT @Transactional: the flush must happen (and fail) inside this try/catch,
    // not later at transaction commit outside it.
    public UserResponse register(RegisterRequest request) {
        String username = request.username().trim();
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        User user = new User(username, email, passwordEncoder.encode(request.password()));
        try {
            return UserResponse.from(userRepository.saveAndFlush(user));
        } catch (DataIntegrityViolationException e) {
            throw toDuplicateException(e);
        }
    }

    public UserResponse getById(UUID id) {
        return userRepository.findById(id).map(UserResponse::from).orElseThrow(UserNotFoundException::new);
    }

    private DuplicateUserException toDuplicateException(DataIntegrityViolationException e) {
        String details = rootMessage(e).toLowerCase(Locale.ROOT);
        if (details.contains(USERNAME_CONSTRAINT)) {
            return new DuplicateUserException("Username is already taken");
        }
        if (details.contains(EMAIL_CONSTRAINT)) {
            return new DuplicateUserException("Email is already registered");
        }
        throw e;
    }

    private String rootMessage(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c.getMessage() != null) {
                sb.append(c.getMessage()).append('\n');
            }
        }
        return sb.toString();
    }
}
