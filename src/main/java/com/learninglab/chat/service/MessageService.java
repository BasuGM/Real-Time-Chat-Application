package com.learninglab.chat.service;

import com.learninglab.chat.dto.ChatMessageResponse;
import com.learninglab.chat.dto.MessagePage;
import com.learninglab.chat.dto.MessageRow;
import com.learninglab.chat.entity.ChatRoom;
import com.learninglab.chat.entity.Message;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.NotRoomMemberException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.exception.UserNotFoundException;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.MessageRepository;
import com.learninglab.chat.repository.RoomMemberRepository;
import com.learninglab.chat.repository.UserRepository;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Service
public class MessageService {

    private final ChatRoomRepository roomRepository;
    private final RoomMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final MessageRepository messageRepository;

    public MessageService(ChatRoomRepository roomRepository, RoomMemberRepository memberRepository,
                          UserRepository userRepository, MessageRepository messageRepository) {
        this.roomRepository = roomRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.messageRepository = messageRepository;
    }

    // The broadcast happens in the controller AFTER this transaction commits (return value -> @SendTo),
    // so subscribers can never see a message that was rolled back.
    @Transactional
    public ChatMessageResponse send(UUID roomId, UUID senderId, String content) {
        // Lock first: serializes senders per room until commit, so seq order == commit order.
        ChatRoom room = roomRepository.findByIdForUpdate(roomId).orElseThrow(RoomNotFoundException::new);
        if (!memberRepository.existsByIdRoomIdAndIdUserId(roomId, senderId)) {
            throw new NotRoomMemberException();
        }
        User sender = userRepository.findById(senderId).orElseThrow(UserNotFoundException::new);
        Message message = new Message(room, sender, content.trim());
        // Flush so the DB-generated seq is read back before we map the response.
        return ChatMessageResponse.from(messageRepository.saveAndFlush(message));
    }

    /**
     * Keyset page of history, newest page first. Fetches limit + 1 rows: the extra row only proves an older
     * page exists (hasMore) and is dropped. Output is reversed to ascending seq so clients can render directly.
     */
    @Transactional(readOnly = true)
    public MessagePage history(UUID roomId, UUID requesterId, Long before, Long after, int limit) {
        if (!roomRepository.existsById(roomId)) {
            throw new RoomNotFoundException();
        }
        if (!memberRepository.existsByIdRoomIdAndIdUserId(roomId, requesterId)) {
            throw new NotRoomMemberException();
        }
        Limit fetch = Limit.of(limit + 1);
        if (after != null) {
            List<MessageRow> rows = messageRepository.findAfter(roomId, after, fetch);
            boolean hasMore = rows.size() > limit;
            List<ChatMessageResponse> messages = (hasMore ? rows.subList(0, limit) : rows).stream()
                    .map(MessageRow::toResponse).toList(); // already ascending
            Long nextAfter = messages.isEmpty() ? null : messages.get(messages.size() - 1).seq();
            return new MessagePage(messages, null, nextAfter, hasMore);
        }
        List<MessageRow> rows = before == null
                ? messageRepository.findNewest(roomId, fetch)
                : messageRepository.findBefore(roomId, before, fetch);
        boolean hasMore = rows.size() > limit;
        List<MessageRow> page = new ArrayList<>(hasMore ? rows.subList(0, limit) : rows);
        Collections.reverse(page); // DB order is seq DESC
        List<ChatMessageResponse> messages = page.stream().map(MessageRow::toResponse).toList();
        Long nextBefore = messages.isEmpty() ? null : messages.get(0).seq();
        return new MessagePage(messages, nextBefore, null, hasMore);
    }
}
