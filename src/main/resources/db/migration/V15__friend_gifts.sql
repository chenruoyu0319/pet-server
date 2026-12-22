CREATE TABLE friend_gifts (
    sender_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    recipient_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    item_code VARCHAR(64) NOT NULL REFERENCES item_definitions(item_code),
    sent_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (sender_id, request_id),
    CHECK (sender_id <> recipient_id)
);

CREATE INDEX friend_gifts_sender_time_idx ON friend_gifts (sender_id, sent_at DESC, request_id DESC);
CREATE INDEX friend_gifts_recipient_time_idx ON friend_gifts (recipient_id, sent_at DESC, request_id DESC);
