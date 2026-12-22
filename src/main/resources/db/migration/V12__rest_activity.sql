ALTER TABLE work_runs
    DROP CONSTRAINT work_runs_activity_reward_check,
    ADD CONSTRAINT work_runs_activity_reward_check CHECK (
        (activity_kind = 'work' AND reward > 0 AND growth_reward = 0 AND souvenir_item_code IS NULL)
        OR (activity_kind = 'study' AND reward = 0 AND growth_reward > 0 AND souvenir_item_code IS NULL)
        OR (activity_kind = 'travel' AND reward = 0 AND growth_reward = 0 AND souvenir_item_code IS NOT NULL)
        OR (activity_kind = 'rest' AND reward = 0 AND growth_reward = 0 AND souvenir_item_code IS NULL)
    );
