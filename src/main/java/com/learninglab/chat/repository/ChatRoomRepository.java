package com.learninglab.chat.repository;

import com.learninglab.chat.entity.ChatRoom;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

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

    /**
     * SELECT ... FOR UPDATE on the room row. Senders to the same room queue here until the holder commits, so
     * seq (assigned at insert) order equals commit order. No entity graph: FOR UPDATE cannot apply to the
     * nullable side of an outer join. Lock wait is capped (3 s) so a stuck holder surfaces as a lock failure.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "3000"))
    @Query("select r from ChatRoom r where r.id = :id")
    Optional<ChatRoom> findByIdForUpdate(@Param("id") UUID id);
}
