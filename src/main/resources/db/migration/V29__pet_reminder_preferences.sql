CREATE TABLE pet_reminder_preferences (
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    kind text NOT NULL CHECK (kind IN ('hunger', 'cleanliness', 'rest')),
    enabled boolean NOT NULL,
    PRIMARY KEY (user_id, kind)
);
