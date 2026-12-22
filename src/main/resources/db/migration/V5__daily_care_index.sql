CREATE INDEX pet_action_records_daily_care_idx
    ON pet_action_records (pet_id, created_at) INCLUDE (action);
