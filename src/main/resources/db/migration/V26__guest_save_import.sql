CREATE TABLE guest_save_imports (
    pet_id uuid PRIMARY KEY REFERENCES pets(id) ON DELETE CASCADE,
    request_id uuid NOT NULL,
    mood text NOT NULL CHECK (mood IN ('normal', 'happy')),
    dirty boolean NOT NULL,
    imported_at timestamptz NOT NULL DEFAULT now()
);
