CREATE TABLE chat_rooms (
    id         UUID        PRIMARY KEY,
    name       VARCHAR(50) NOT NULL,
    created_by UUID        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_chat_rooms_created_by FOREIGN KEY (created_by) REFERENCES users (id)
);

CREATE UNIQUE INDEX uk_chat_rooms_name_lower ON chat_rooms (lower(name));
CREATE INDEX idx_chat_rooms_created_at ON chat_rooms (created_at DESC);
