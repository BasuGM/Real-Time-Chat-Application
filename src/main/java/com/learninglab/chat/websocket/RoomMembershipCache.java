package com.learninglab.chat.websocket;

import com.learninglab.chat.event.RoomMembershipChanged;
import com.learninglab.chat.repository.RoomMemberRepository;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory room to member-ids view used on the hot outbound path (one lookup per delivered frame), so it never
 * touches the DB after the first load. Lazy per room; kept fresh by committed membership events.
 * Single-instance only: with several app instances each would need its own invalidation signal.
 * Entries are never evicted (one small set per room that has had traffic).
 */
@Component
public class RoomMembershipCache {

    private final ConcurrentHashMap<UUID, Set<UUID>> rooms = new ConcurrentHashMap<>();
    private final RoomMemberRepository memberRepository;

    public RoomMembershipCache(RoomMemberRepository memberRepository) {
        this.memberRepository = memberRepository;
    }

    public boolean isMember(UUID roomId, UUID userId) {
        // computeIfAbsent is atomic per key: concurrent first lookups load once, and every other compute* on the
        // same key waits for it. The loaded set is a concurrent set, so it is safe to read while events mutate it.
        return rooms.computeIfAbsent(roomId, id -> {
            Set<UUID> members = ConcurrentHashMap.newKeySet();
            members.addAll(memberRepository.findUserIdsByRoomId(id));
            return members;
        }).contains(userId);
    }

    public boolean isCached(UUID roomId) {
        return rooms.containsKey(roomId);
    }

    @Order(0) // cache updates before the LEFT event is broadcast
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMembershipChanged(RoomMembershipChanged e) {
        // computeIfPresent ONLY. If the room is not cached, do nothing: the next isMember() loads the committed
        // state from the DB, which already includes this change (AFTER_COMMIT). Using put/computeIfAbsent here
        // would be wrong: it could create a set holding just this one user, which isMember() would then trust as
        // the full member list. If a load and this event race, computeIfPresent and computeIfAbsent exclude each
        // other on the key: either the event runs first (no entry, no-op, the load then reads committed data) or
        // after the load finishes (applies to the loaded set; add/remove are idempotent, so a load that already
        // saw the change is unharmed). A plain HashMap could not give this: its compound check-then-act is
        // not atomic, and concurrent mutation can corrupt it.
        rooms.computeIfPresent(e.roomId(), (id, members) -> {
            if (e.type() == RoomMembershipChanged.Type.JOINED) {
                members.add(e.userId());
            } else {
                members.remove(e.userId());
            }
            return members;
        });
    }
}
