ALTER TABLE work_runs
    ADD COLUMN program VARCHAR(24)
    CHECK (program IS NULL OR (activity_kind = 'work' AND program = 'plaza_shift'));
