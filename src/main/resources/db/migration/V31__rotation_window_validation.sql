ALTER TABLE activity_rotation_windows
    ADD CONSTRAINT activity_rotation_code_format CHECK (code ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    ADD CONSTRAINT activity_rotation_label_visible CHECK (label ~ '[^[:space:]]'),
    ADD CONSTRAINT activity_rotation_finite_dates CHECK (isfinite(starts_at) AND isfinite(ends_at) AND isfinite(claim_until));
