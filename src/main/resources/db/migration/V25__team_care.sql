CREATE TABLE team_care_goals (
    id UUID PRIMARY KEY,
    initiator_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    partner_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    invite_day DATE NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    accepted_at TIMESTAMPTZ,
    declined_at TIMESTAMPTZ,
    closed_at TIMESTAMPTZ,
    initiator_claimed BOOLEAN NOT NULL DEFAULT false,
    partner_claimed BOOLEAN NOT NULL DEFAULT false,
    CHECK (initiator_id <> partner_id),
    CHECK (accepted_at IS NULL OR declined_at IS NULL)
);

CREATE UNIQUE INDEX team_care_one_open_pair_idx ON team_care_goals
    (LEAST(initiator_id, partner_id), GREATEST(initiator_id, partner_id)) WHERE closed_at IS NULL;
CREATE UNIQUE INDEX team_care_one_pair_per_day_idx ON team_care_goals
    (LEAST(initiator_id, partner_id), GREATEST(initiator_id, partner_id), invite_day) WHERE declined_at IS NULL;
CREATE INDEX team_care_initiator_idx ON team_care_goals (initiator_id, created_at DESC);
CREATE INDEX team_care_partner_idx ON team_care_goals (partner_id, created_at DESC);
