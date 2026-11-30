package com.learninglab.chat.repository;

import com.learninglab.chat.dto.MessageRow;
import com.learninglab.chat.entity.Message;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface MessageRepository extends JpaRepository<Message, UUID> {

    // Keyset pagination: both queries are served by idx_messages_room_seq (room_id, seq DESC). No OFFSET.
    @Query("""
            select new com.learninglab.chat.dto.MessageRow(m.id, m.seq, m.room.id, s.id, s.username, m.content, m.createdAt)
            from Message m join m.sender s
            where m.room.id = :roomId
            order by m.seq desc
            """)
    List<MessageRow> findNewest(@Param("roomId") UUID roomId, Limit limit);

    // Gap-fill (reconnect): oldest-first after a known seq; same index, scanned forward.
    @Query("""
            select new com.learninglab.chat.dto.MessageRow(m.id, m.seq, m.room.id, s.id, s.username, m.content, m.createdAt)
            from Message m join m.sender s
            where m.room.id = :roomId and m.seq > :after
            order by m.seq asc
            """)
    List<MessageRow> findAfter(@Param("roomId") UUID roomId, @Param("after") long after, Limit limit);

    @Query("""
            select new com.learninglab.chat.dto.MessageRow(m.id, m.seq, m.room.id, s.id, s.username, m.content, m.createdAt)
            from Message m join m.sender s
            where m.room.id = :roomId and m.seq < :before
            order by m.seq desc
            """)
    List<MessageRow> findBefore(@Param("roomId") UUID roomId, @Param("before") long before, Limit limit);
}
