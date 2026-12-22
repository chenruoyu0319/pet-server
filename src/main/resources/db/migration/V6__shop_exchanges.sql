CREATE TABLE shop_exchanges (
    user_id UUID NOT NULL REFERENCES wallets(user_id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    item_code VARCHAR(64) NOT NULL REFERENCES item_definitions(item_code),
    cost BIGINT NOT NULL CHECK (cost > 0),
    exchanged_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, request_id)
);
