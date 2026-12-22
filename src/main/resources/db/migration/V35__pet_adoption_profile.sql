ALTER TABLE pets
    ADD COLUMN name VARCHAR(16),
    ADD COLUMN egg_choice VARCHAR(12),
    ADD CONSTRAINT pet_adoption_profile_valid CHECK (
        (name IS NULL AND egg_choice IS NULL)
        OR (name IS NOT NULL AND length(btrim(name)) BETWEEN 1 AND 16
            AND egg_choice IS NOT NULL AND egg_choice IN ('blue', 'violet'))
    );
