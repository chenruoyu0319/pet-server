INSERT INTO item_definitions (item_code, display_name) VALUES ('travel_postcard', '旅行明信片');

ALTER TABLE work_runs
    DROP CONSTRAINT work_runs_reward_check,
    ADD COLUMN activity_kind VARCHAR(16) NOT NULL DEFAULT 'work',
    ADD COLUMN growth_reward BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN souvenir_item_code VARCHAR(64) REFERENCES item_definitions(item_code),
    ADD CONSTRAINT work_runs_activity_reward_check CHECK (
        (activity_kind = 'work' AND reward > 0 AND growth_reward = 0 AND souvenir_item_code IS NULL)
        OR (activity_kind = 'study' AND reward = 0 AND growth_reward > 0 AND souvenir_item_code IS NULL)
        OR (activity_kind = 'travel' AND reward = 0 AND growth_reward = 0 AND souvenir_item_code IS NOT NULL)
    );
