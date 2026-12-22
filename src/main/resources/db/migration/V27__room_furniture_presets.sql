CREATE TABLE room_furniture_presets (
    room_id uuid NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    id uuid NOT NULL,
    name text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 24),
    placements jsonb NOT NULL CHECK (jsonb_typeof(placements) = 'array' AND jsonb_array_length(placements) <= 5),
    created_at timestamptz NOT NULL DEFAULT now(),
    removed_at timestamptz,
    PRIMARY KEY (room_id, id)
);

CREATE UNIQUE INDEX room_furniture_presets_active_name
    ON room_furniture_presets (room_id, lower(name)) WHERE removed_at IS NULL;
