CREATE TABLE room_guestbook (
    id UUID PRIMARY KEY,
    room_id UUID NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    author_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    content TEXT NOT NULL CHECK (char_length(content) BETWEEN 1 AND 280),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,
    UNIQUE (room_id, author_id, request_id)
);

CREATE INDEX room_guestbook_recent_idx ON room_guestbook (room_id, created_at DESC, id DESC) WHERE deleted_at IS NULL;
