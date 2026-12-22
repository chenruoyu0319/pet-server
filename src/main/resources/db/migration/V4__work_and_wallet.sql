CREATE TABLE wallets (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    balance BIGINT NOT NULL DEFAULT 0 CHECK (balance >= 0)
);

CREATE TABLE wallet_entries (
    user_id UUID NOT NULL REFERENCES wallets(user_id) ON DELETE CASCADE,
    kind VARCHAR(32) NOT NULL,
    source_id VARCHAR(64) NOT NULL,
    delta BIGINT NOT NULL CHECK (delta <> 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, kind, source_id)
);

CREATE TABLE work_runs (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    started_at TIMESTAMPTZ NOT NULL,
    finishes_at TIMESTAMPTZ NOT NULL CHECK (finishes_at > started_at),
    reward BIGINT NOT NULL CHECK (reward > 0),
    claimed_at TIMESTAMPTZ CHECK (claimed_at IS NULL OR claimed_at >= finishes_at)
);
CREATE UNIQUE INDEX work_runs_one_unclaimed_per_user_idx ON work_runs (user_id)
WHERE claimed_at IS NULL;
