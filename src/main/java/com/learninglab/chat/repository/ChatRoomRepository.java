package com.learninglab.chat.repository;

import com.learninglab.chat.entity.ChatRoom;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ChatRoomRepository extends JpaRepository<ChatRoom, UUID> {

    // Fetch the creator in the same query (join) so mapping to DTOs doesn't trigger N+1 lazy loads.
    @Override
    @EntityGraph(attributePaths = "createdBy")
    Page<ChatRoom> findAll(Pageable pageable);

    @Override
    @EntityGraph(attributePaths = "createdBy")
    Optional<ChatRoom> findById(UUID id);
}
