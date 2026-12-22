ALTER TABLE team_care_goals
    ADD COLUMN kind text NOT NULL DEFAULT 'care' CHECK (kind IN ('care', 'outing')),
    ADD COLUMN expires_at timestamptz CHECK (expires_at > created_at);
