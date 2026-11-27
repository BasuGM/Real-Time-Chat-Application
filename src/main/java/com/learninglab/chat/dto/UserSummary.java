package com.learninglab.chat.dto;

import com.learninglab.chat.entity.User;

import java.util.UUID;

public record UserSummary(UUID id, String username) {

    public static UserSummary from(User user) {
        return new UserSummary(user.getId(), user.getUsername());
    }
}
