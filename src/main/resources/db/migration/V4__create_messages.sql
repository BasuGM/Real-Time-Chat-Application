CREATE TABLE messages (
    id         UUID        PRIMARY KEY,
    -- Monotonic ordering key assigned by the database at INSERT time (see DATABASE_DESIGN.md).
    seq        BIGINT      GENERATED ALWAYS AS IDENTITY NOT NULL UNIQUE,
    room_id    UUID        NOT NULL REFERENCES chat_rooms (id) ON DELETE CASCADE,
    sender_id  UUID        NOT NULL REFERENCES users (id),
    content    TEXT        NOT NULL CHECK (char_length(content) BETWEEN 1 AND 2000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_messages_room_seq ON messages (room_id, seq DESC);
