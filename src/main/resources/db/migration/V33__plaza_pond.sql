INSERT INTO item_definitions (item_code, display_name) VALUES
    ('pond_fry', '小鲤鱼苗'), ('pond_carp', '小鲤鱼');

INSERT INTO inventories (user_id, item_code, quantity)
SELECT id, 'pond_fry', 1 FROM users ON CONFLICT DO NOTHING;

CREATE TABLE pond_fish (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    id UUID NOT NULL,
    stocked_at TIMESTAMPTZ NOT NULL,
    ready_at TIMESTAMPTZ NOT NULL CHECK (ready_at > stocked_at),
    harvested_at TIMESTAMPTZ CHECK (harvested_at >= ready_at),
    PRIMARY KEY (user_id, id)
);
CREATE UNIQUE INDEX pond_fish_one_active ON pond_fish (user_id) WHERE harvested_at IS NULL;
