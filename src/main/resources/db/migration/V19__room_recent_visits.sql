CREATE TABLE room_recent_visits (
    room_id UUID NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    visitor_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    visited_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (room_id, visitor_id)
);

CREATE INDEX room_recent_visits_latest_idx ON room_recent_visits (room_id, visited_at DESC, visitor_id DESC);
