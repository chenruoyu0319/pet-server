CREATE SEQUENCE room_guestbook_read_seq;

ALTER TABLE room_guestbook ADD COLUMN read_order BIGINT;

WITH ordered AS (SELECT id, row_number() OVER (ORDER BY created_at, id) AS position FROM room_guestbook)
UPDATE room_guestbook g SET read_order = ordered.position FROM ordered WHERE g.id = ordered.id;

SELECT setval('room_guestbook_read_seq', COALESCE(max(read_order), 0) + 1, false) FROM room_guestbook;

ALTER TABLE room_guestbook
    ALTER COLUMN read_order SET DEFAULT nextval('room_guestbook_read_seq'),
    ALTER COLUMN read_order SET NOT NULL;
ALTER SEQUENCE room_guestbook_read_seq OWNED BY room_guestbook.read_order;

ALTER TABLE rooms ADD COLUMN guestbook_read_order BIGINT NOT NULL DEFAULT 0 CHECK (guestbook_read_order >= 0);
CREATE INDEX room_guestbook_visible_order_idx ON room_guestbook (room_id, read_order DESC) WHERE deleted_at IS NULL;
