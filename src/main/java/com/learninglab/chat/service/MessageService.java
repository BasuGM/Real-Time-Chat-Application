package com.learninglab.chat.service;

import com.learninglab.chat.dto.ChatMessageResponse;
import com.learninglab.chat.entity.Message;
import com.learninglab.chat.entity.User;
import com.learninglab.chat.exception.NotRoomMemberException;
import com.learninglab.chat.exception.RoomNotFoundException;
import com.learninglab.chat.exception.UserNotFoundException;
import com.learninglab.chat.repository.ChatRoomRepository;
import com.learninglab.chat.repository.MessageRepository;
import com.learninglab.chat.repository.RoomMemberRepository;
import com.learninglab.chat.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
        if (!roomRepository.existsById(roomId)) {
            throw new RoomNotFoundException();
        }
        if (!memberRepository.existsByIdRoomIdAndIdUserId(roomId, senderId)) {
            throw new NotRoomMemberException();
        }
        User sender = userRepository.findById(senderId).orElseThrow(UserNotFoundException::new);
        Message message = new Message(roomRepository.getReferenceById(roomId), sender, content.trim());
        // Flush so the DB-generated seq is read back before we map the response.
        return ChatMessageResponse.from(messageRepository.saveAndFlush(message));
    }
}
