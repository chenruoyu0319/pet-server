CREATE TABLE users (
    id UUID PRIMARY KEY,
    username VARCHAR(32) NOT NULL UNIQUE CHECK (username ~ '^[a-z0-9_]{3,32}$'),
    password_hash VARCHAR(255) NOT NULL,
    nickname VARCHAR(64) NOT NULL CHECK (length(btrim(nickname)) > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE auth_sessions (
    token_hash BYTEA PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at > created_at)
);
CREATE INDEX auth_sessions_user_idx ON auth_sessions (user_id);
CREATE INDEX auth_sessions_expiry_idx ON auth_sessions (expires_at);

CREATE TABLE pets (
    id UUID PRIMARY KEY,
    owner_user_id UUID NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    satiety SMALLINT NOT NULL DEFAULT 60 CHECK (satiety BETWEEN 0 AND 100),
    mood VARCHAR(16) NOT NULL DEFAULT 'NORMAL' CHECK (mood IN ('NORMAL', 'HAPPY')),
    dirty BOOLEAN NOT NULL DEFAULT false,
    growth BIGINT NOT NULL DEFAULT 0 CHECK (growth >= 0),
    last_settled_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE item_definitions (
    item_code VARCHAR(64) PRIMARY KEY,
    display_name VARCHAR(64) NOT NULL
);

INSERT INTO item_definitions (item_code, display_name) VALUES
    ('food_basic', '点心'),
    ('soap_basic', '肥皂');

CREATE TABLE inventories (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    item_code VARCHAR(64) NOT NULL REFERENCES item_definitions(item_code),
    quantity INTEGER NOT NULL CHECK (quantity >= 0),
    PRIMARY KEY (user_id, item_code)
);

CREATE TABLE pet_action_records (
    pet_id UUID NOT NULL REFERENCES pets(id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    action VARCHAR(16) NOT NULL CHECK (action IN ('feed', 'clean', 'play')),
    item_code VARCHAR(64) REFERENCES item_definitions(item_code),
    result JSONB NOT NULL CHECK (jsonb_typeof(result) = 'object'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (pet_id, request_id)
);
