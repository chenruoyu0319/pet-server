CREATE INDEX work_runs_travel_journal_idx ON work_runs (user_id, claimed_at DESC, id DESC)
WHERE activity_kind = 'travel' AND claimed_at IS NOT NULL;
