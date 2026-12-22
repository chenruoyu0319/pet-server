CREATE INDEX wallet_entries_history_idx ON wallet_entries (user_id, created_at DESC, kind DESC, source_id DESC);
