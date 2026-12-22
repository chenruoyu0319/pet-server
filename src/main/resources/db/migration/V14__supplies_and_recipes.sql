INSERT INTO item_definitions (item_code, display_name) VALUES
    ('food_stew', '暖汤'),
    ('food_porridge', '麦片粥');

ALTER TABLE shop_exchanges
    DROP CONSTRAINT shop_exchanges_cost_check,
    ADD COLUMN ingredient_code VARCHAR(64) REFERENCES item_definitions(item_code),
    ADD COLUMN ingredient_quantity INTEGER,
    ADD CONSTRAINT shop_exchanges_price_check CHECK (
        (cost > 0 AND ingredient_code IS NULL AND ingredient_quantity IS NULL)
        OR (cost = 0 AND ingredient_code IS NOT NULL AND ingredient_quantity IS NOT NULL AND ingredient_quantity > 0)
    );
