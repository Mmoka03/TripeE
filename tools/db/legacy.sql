-- Run in a read-only transaction before recording any Flyway baseline.
BEGIN READ ONLY;
SET LOCAL search_path = pg_catalog, tripee;
DO $check$
DECLARE
    versions integer[] := '{}';
    v integer;
    item record;
    rel text;
BEGIN
    IF to_regclass('tripee.flyway_schema_history') IS NOT NULL THEN
        RAISE EXCEPTION 'Already managed by Flyway. Run pnpm db:setup.';
    END IF;
    IF to_regclass('tripee.schema_migration') IS NOT NULL THEN
        SELECT array_agg(version ORDER BY version) INTO versions FROM tripee.schema_migration;
        IF versions IS NULL OR versions NOT IN (ARRAY[2], ARRAY[2,3], ARRAY[2,3,4]) THEN
            RAISE EXCEPTION 'Unknown legacy migration history: %', versions;
        END IF;
    END IF;
    v := 1 + cardinality(versions);
    FOREACH rel IN ARRAY ARRAY['city', 'city_revision', 'audit_event', 'photo_asset',
        'revision_photo', 'photo_cleanup_job', 'country', 'tag', 'admin_account',
        'source_document', 'content_item', 'content_source', 'revision_tag', 'safety_revision',
        'safety_source', 'safety_item', 'city_edit_lock']
    LOOP
        IF to_regclass('tripee.' || rel) IS NULL THEN
            RAISE EXCEPTION 'Required legacy table missing: %', rel;
        END IF;
    END LOOP;
    FOR item IN SELECT * FROM (VALUES
        (1,'city','published_revision_id'), (1,'city_revision','edit_version'),
        (2,'source_document','publisher_type'), (2,'source_document','channel'),
        (2,'source_document','source_published_at'), (2,'safety_revision','country_id'),
        (2,'safety_source','evidence_excerpt'), (2,'safety_item','reliability_status'),
        (2,'safety_source_check','slot_at'), (2,'safety_current_source','source_document_id'),
        (3,'content_item','illustration_code'),
        (4,'photo_asset','rights_version'), (4,'photo_asset','original_key'),
        (4,'photo_asset','large_key'), (4,'photo_asset','blocked_at'),
        (4,'revision_photo','focus_x'), (4,'revision_photo','focus_y'),
        (4,'photo_rights_evidence','rights_snapshot')
    ) AS fields(since, tbl, col)
    LOOP
        IF (v >= item.since) IS DISTINCT FROM EXISTS (
            SELECT FROM information_schema.columns WHERE table_schema='tripee'
                AND table_name=item.tbl AND column_name=item.col
        ) THEN
            RAISE EXCEPTION 'Legacy V% does not match %.%', v, item.tbl, item.col;
        END IF;
    END LOOP;
    -- PR #15 may have added both retry fields without a legacy version number.
    IF EXISTS (SELECT FROM information_schema.columns WHERE table_schema='tripee'
        AND table_name='photo_cleanup_job' AND column_name IN ('failure_count','next_attempt_at'))
    AND (SELECT count(*) FROM information_schema.columns WHERE table_schema='tripee'
        AND table_name='photo_cleanup_job'
        AND ((column_name='failure_count' AND udt_name='int4' AND is_nullable='NO' AND column_default='0')
          OR (column_name='next_attempt_at' AND udt_name='timestamptz' AND is_nullable='YES'
              AND column_default='CURRENT_TIMESTAMP'))) <> 2 THEN
        RAISE EXCEPTION 'Unexpected photo_cleanup_job retry columns; check PR #15 before adoption';
    END IF;
    PERFORM set_config('tripee.legacy_version', v::text, true);
END;
$check$;
SELECT current_setting('tripee.legacy_version');
ROLLBACK;
