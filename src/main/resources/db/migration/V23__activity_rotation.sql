CREATE TABLE activity_rotation_windows (
    code VARCHAR(32) PRIMARY KEY,
    label VARCHAR(80) NOT NULL,
    activity_kind VARCHAR(16) NOT NULL CHECK (activity_kind IN ('work', 'study', 'travel', 'rest')),
    target INTEGER NOT NULL CHECK (target > 0),
    reward BIGINT NOT NULL CHECK (reward > 0),
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at TIMESTAMPTZ NOT NULL CHECK (ends_at > starts_at),
    claim_until TIMESTAMPTZ NOT NULL CHECK (claim_until > ends_at),
    EXCLUDE USING gist (tstzrange(starts_at, ends_at, '[)') WITH &&)
);

INSERT INTO activity_rotation_windows (code, label, activity_kind, target, reward, starts_at, ends_at, claim_until)
SELECT 'cozy-week-' || (week + 1),
       (ARRAY['出门看看', '好好学习', '劳逸结合'])[week % 3 + 1],
       (ARRAY['travel', 'study', 'rest'])[week % 3 + 1],
       2, 4,
       TIMESTAMPTZ '2026-11-30 00:00:00+08' + week * INTERVAL '7 days',
       TIMESTAMPTZ '2026-11-30 00:00:00+08' + (week + 1) * INTERVAL '7 days',
       TIMESTAMPTZ '2026-11-30 00:00:00+08' + (week + 1) * INTERVAL '7 days' + INTERVAL '2 days'
FROM generate_series(0, 11) AS week;
