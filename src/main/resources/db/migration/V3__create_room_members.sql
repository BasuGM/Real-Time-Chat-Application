CREATE TABLE room_members (
    room_id   UUID        NOT NULL REFERENCES chat_rooms (id) ON DELETE CASCADE,
    user_id   UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    joined_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (room_id, user_id)
);

CREATE INDEX idx_room_members_user ON room_members (user_id);

-- Existing room creators become members of their rooms.
INSERT INTO room_members (room_id, user_id, joined_at)
SELECT id, created_by, created_at FROM chat_rooms;
