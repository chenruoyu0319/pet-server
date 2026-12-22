CREATE TABLE memory_games (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    board VARCHAR(12) NOT NULL CHECK (board ~ '^[0-5]{12}$'),
    matched INTEGER NOT NULL DEFAULT 0 CHECK (matched BETWEEN 0 AND 4095),
    first_card INTEGER CHECK (first_card BETWEEN 0 AND 11),
    second_card INTEGER CHECK (second_card IS NULL OR (second_card BETWEEN 0 AND 11 AND first_card IS NOT NULL AND second_card <> first_card)),
    moves INTEGER NOT NULL DEFAULT 0 CHECK (moves >= 0),
    revision INTEGER NOT NULL DEFAULT 0 CHECK (revision >= 0),
    reward BIGINT NOT NULL DEFAULT 0 CHECK (reward >= 0),
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ CHECK (completed_at IS NULL OR (completed_at >= started_at AND matched = 4095)),
    ended_at TIMESTAMPTZ CHECK (ended_at IS NULL OR (ended_at >= started_at AND completed_at IS NULL))
);

CREATE UNIQUE INDEX memory_games_active_idx ON memory_games (user_id) WHERE completed_at IS NULL AND ended_at IS NULL;
CREATE INDEX memory_games_history_idx ON memory_games (user_id, completed_at DESC, id DESC) WHERE completed_at IS NOT NULL;

CREATE TABLE memory_flips (
    game_id UUID NOT NULL REFERENCES memory_games(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    card INTEGER NOT NULL CHECK (card BETWEEN 0 AND 11),
    result JSONB NOT NULL,
    PRIMARY KEY (game_id, request_id)
);
