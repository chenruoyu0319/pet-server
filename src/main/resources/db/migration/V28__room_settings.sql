ALTER TABLE rooms
    ADD COLUMN backdrop text NOT NULL DEFAULT 'warm' CHECK (backdrop IN ('warm', 'garden')),
    ADD COLUMN lighting text NOT NULL DEFAULT 'day' CHECK (lighting IN ('day', 'lamplight', 'moonlight')),
    ADD COLUMN visits_open boolean NOT NULL DEFAULT true,
    ADD COLUMN settings_revision bigint NOT NULL DEFAULT 0 CHECK (settings_revision >= 0);
