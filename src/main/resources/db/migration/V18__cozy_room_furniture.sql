INSERT INTO item_definitions (item_code, display_name) VALUES
    ('furniture_plant', '陶盆绿植'),
    ('furniture_radio', '木壳收音机');

ALTER TABLE room_furniture
    DROP CONSTRAINT room_furniture_slot_check,
    DROP CONSTRAINT room_furniture_item_code_check,
    ADD CONSTRAINT room_furniture_slot_check CHECK (slot IN ('left', 'middle', 'right', 'far_left', 'far_right')),
    ADD CONSTRAINT room_furniture_item_code_check
        CHECK (item_code IN ('furniture_lamp', 'furniture_cushion', 'furniture_plant', 'furniture_radio'));
