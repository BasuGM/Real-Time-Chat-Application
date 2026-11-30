package com.learninglab.chat.repository;

import com.learninglab.chat.dto.MemberResponse;
import com.learninglab.chat.entity.RoomMember;
import com.learninglab.chat.entity.RoomMemberId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface RoomMemberRepository extends JpaRepository<RoomMember, RoomMemberId> {

    // Atomic and idempotent: concurrent joins of the same (room, user) cannot raise a unique violation
    // (which would poison a Postgres transaction); the loser just gets 0 affected rows.
    @Modifying
    @Query(nativeQuery = true, value = "INSERT INTO room_members (room_id, user_id, joined_at) "
            + "VALUES (:roomId, :userId, now()) ON CONFLICT DO NOTHING")
    int insertIfAbsent(@Param("roomId") UUID roomId, @Param("userId") UUID userId);

    @Modifying
    @Query("delete from RoomMember m where m.id.roomId = :roomId and m.id.userId = :userId")
    int deleteMembership(@Param("roomId") UUID roomId, @Param("userId") UUID userId);

    boolean existsByIdRoomIdAndIdUserId(UUID roomId, UUID userId);

    @Query("select m.id.userId from RoomMember m where m.id.roomId = :roomId")
    List<UUID> findUserIdsByRoomId(@Param("roomId") UUID roomId);

    // Constructor projection: selects exactly 3 columns instead of hydrating RoomMember + User entities.
    @Query("select new com.learninglab.chat.dto.MemberResponse(u.id, u.username, m.joinedAt) "
            + "from RoomMember m join m.user u where m.id.roomId = :roomId "
            + "order by m.joinedAt asc, u.id asc")
    List<MemberResponse> findMembers(@Param("roomId") UUID roomId);
}
