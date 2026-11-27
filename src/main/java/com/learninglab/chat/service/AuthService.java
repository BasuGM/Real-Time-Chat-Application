package com.learninglab.chat.service;

import com.learninglab.chat.dto.LoginRequest;
import com.learninglab.chat.dto.TokenResponse;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.InvalidCredentialsException;
import com.learninglab.chat.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Locale;

// Separate from UserService: registration manages user data, login is about credentials/tokens.
@Service
public class AuthService {

    // BCrypt hash (cost 10) of a random string; compared against when the email is unknown so
    // that "no such user" costs the same as "wrong password" (no timing-based user enumeration).
    static final String DUMMY_HASH = "$2a$10$x0wB8I9sXJWbBYh.dOSzg.ogHIysvnB/IS2sFd9GmGriPhdgN5QB2";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    public TokenResponse login(LoginRequest request) {
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        User user = userRepository.findByEmail(email).orElse(null);
        if (user == null) {
            passwordEncoder.matches(request.password(), DUMMY_HASH);
            throw new InvalidCredentialsException();
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        return TokenResponse.bearer(jwtService.issue(user), jwtService.ttlSeconds());
    }
}
