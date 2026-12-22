ALTER TABLE rooms ADD COLUMN badge_code VARCHAR(32)
    CHECK (badge_code IN ('growing', 'weekend_trip', 'cozy_corner')),
    ADD COLUMN badge_revision BIGINT NOT NULL DEFAULT 0 CHECK (badge_revision >= 0);
