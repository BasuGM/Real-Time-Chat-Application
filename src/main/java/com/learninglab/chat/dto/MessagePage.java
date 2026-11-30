package com.learninglab.chat.dto;

import java.util.List;

/** One page of history: messages oldest-first; pass nextBefore as ?before= to fetch the next older page. */
public record MessagePage(List<ChatMessageResponse> messages, Long nextBefore, boolean hasMore) {
}
