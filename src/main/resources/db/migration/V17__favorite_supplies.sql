CREATE TABLE favorite_supplies (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    item_code VARCHAR(64) NOT NULL REFERENCES item_definitions(item_code),
    PRIMARY KEY (user_id, item_code)
);
