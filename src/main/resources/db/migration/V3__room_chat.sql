CREATE TABLE room_chat (
    id UUID PRIMARY KEY,
    room_id UUID NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    sender_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    content VARCHAR(280) NOT NULL CHECK (length(btrim(content)) BETWEEN 1 AND 280),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX room_chat_history_idx ON room_chat (room_id, created_at DESC, id DESC);
