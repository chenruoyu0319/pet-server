INSERT INTO item_definitions (item_code, display_name) VALUES
    ('furniture_lamp', '复古台灯'),
    ('furniture_cushion', '格纹坐垫');

ALTER TABLE rooms ADD COLUMN furniture_revision BIGINT NOT NULL DEFAULT 0 CHECK (furniture_revision >= 0);

CREATE TABLE room_furniture (
    room_id UUID NOT NULL REFERENCES rooms(id) ON DELETE CASCADE,
    slot VARCHAR(12) NOT NULL CHECK (slot IN ('left', 'middle', 'right')),
    item_code VARCHAR(64) NOT NULL REFERENCES item_definitions(item_code)
        CHECK (item_code IN ('furniture_lamp', 'furniture_cushion')),
    PRIMARY KEY (room_id, slot)
);
