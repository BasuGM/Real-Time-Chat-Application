package com.learninglab.chat.dto;

import java.util.List;

/**
 * One page of history, messages always ascending by seq.
 * <ul>
 *   <li>default / before mode: nextBefore = oldest seq in the page (pass as ?before= for the next older page);
 *       nextAfter is null; hasMore = older messages exist.</li>
 *   <li>after mode: nextAfter = newest seq in the page (pass as ?after= for the next newer page); nextBefore is
 *       null; hasMore = newer messages exist.</li>
 * </ul>
 * Both cursors are null for an empty page. In after mode an empty page means "caught up": reuse your old cursor.
 */
public record MessagePage(List<ChatMessageResponse> messages, Long nextBefore, Long nextAfter, boolean hasMore) {
}
