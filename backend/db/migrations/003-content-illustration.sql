BEGIN;
SET LOCAL search_path = tripee, public;
SELECT pg_advisory_xact_lock(hashtextextended('tripee schema migrations', 0));

DO $migration$
BEGIN
    IF EXISTS (SELECT FROM schema_migration WHERE version = 3) THEN
        RETURN;
    END IF;

    ALTER TABLE content_item
        ADD COLUMN illustration_code varchar(30),
        ADD CONSTRAINT ck_content_illustration_code CHECK (
            illustration_code IS NULL OR (
                kind = 'EXPERIENCE' AND illustration_code COLLATE "C" ~ '^[A-Z][A-Z0-9_]{0,29}$'
            )
        );

    INSERT INTO schema_migration(version) VALUES (3);
END;
$migration$;
COMMIT;
