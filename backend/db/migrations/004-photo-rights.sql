-- 기존 파일과 권리 확인 기록을 유지한 채 사진별 공개 제어와 증빙 보존을 추가한다.
BEGIN;
SET LOCAL search_path = tripee, public;
SELECT pg_advisory_xact_lock(hashtextextended('tripee schema migrations', 0));

DO $migration$
BEGIN
    IF EXISTS (SELECT FROM schema_migration WHERE version = 4) THEN
        RETURN;
    END IF;

    ALTER TABLE photo_asset
        ADD COLUMN original_key varchar(512),
        ADD COLUMN large_key varchar(512),
        ADD COLUMN original_sha256 varchar(64),
        ADD COLUMN uploaded_at timestamptz,
        ADD COLUMN first_linked_at timestamptz,
        ADD COLUMN source_kind varchar(12),
        ADD COLUMN work_title varchar(500),
        ADD COLUMN blocked_at timestamptz,
        ADD COLUMN rights_version bigint NOT NULL DEFAULT 1,
        ALTER COLUMN source_url DROP NOT NULL,
        ADD CONSTRAINT uq_photo_original_key UNIQUE (original_key),
        ADD CONSTRAINT uq_photo_large_key UNIQUE (large_key),
        ADD CONSTRAINT ck_photo_original_key CHECK (original_key IS NULL OR original_key ~ '[^[:space:]]'),
        ADD CONSTRAINT ck_photo_large_key CHECK (large_key IS NULL OR large_key ~ '[^[:space:]]'),
        ADD CONSTRAINT ck_photo_original_sha256 CHECK (
            original_sha256 IS NULL OR original_sha256 COLLATE "C" ~ '^[a-f0-9]{64}$'),
        ADD CONSTRAINT ck_photo_source_kind CHECK (source_kind IS NULL OR source_kind IN ('SELF','CC0','CC_BY')),
        ADD CONSTRAINT ck_photo_source_details CHECK (
            CASE WHEN source_kind = 'SELF' THEN
                original_key IS NOT NULL AND creator_name IS NOT NULL AND usage_note IS NOT NULL
            ELSE source_url IS NOT NULL END),
        ADD CONSTRAINT ck_photo_work_title CHECK (work_title IS NULL OR work_title ~ '[^[:space:]]'),
        ADD CONSTRAINT ck_photo_rights_version CHECK (rights_version > 0);

    -- 과거 업로드 시각은 추정하지 않는다. 24시간 정리 대상에 이관 사진이 들어가면 안 된다.
    ALTER TABLE photo_asset ALTER COLUMN uploaded_at SET DEFAULT CURRENT_TIMESTAMP;
    CREATE INDEX ix_photo_city_hash ON photo_asset(city_id, original_sha256);
    CREATE INDEX ix_photo_unlinked_upload ON photo_asset(uploaded_at)
        WHERE first_linked_at IS NULL AND uploaded_at IS NOT NULL;

    ALTER TABLE revision_photo
        ADD COLUMN focus_x smallint NOT NULL DEFAULT 50,
        ADD COLUMN focus_y smallint NOT NULL DEFAULT 50,
        ADD CONSTRAINT ck_photo_focus_x CHECK (focus_x BETWEEN 0 AND 100),
        ADD CONSTRAINT ck_photo_focus_y CHECK (focus_y BETWEEN 0 AND 100);

    CREATE TABLE photo_rights_evidence (
        id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
        city_ref_id bigint NOT NULL,
        photo_ref_id bigint NOT NULL,
        checked_by bigint NOT NULL REFERENCES admin_account(id) ON DELETE RESTRICT,
        checked_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
        rights_snapshot jsonb NOT NULL,
        evidence_key varchar(512),
        last_public_end_at timestamptz,
        retention_hold boolean NOT NULL DEFAULT false,
        CONSTRAINT ck_photo_evidence_refs CHECK (city_ref_id > 0 AND photo_ref_id > 0),
        CONSTRAINT ck_photo_evidence_snapshot CHECK (jsonb_typeof(rights_snapshot) = 'object'),
        CONSTRAINT uq_photo_evidence_key UNIQUE (evidence_key),
        CONSTRAINT ck_photo_evidence_key CHECK (evidence_key IS NULL OR evidence_key ~ '[^[:space:]]')
    );
    CREATE INDEX ix_photo_evidence_history ON photo_rights_evidence(photo_ref_id, checked_at DESC);

    ALTER TABLE audit_event
        DROP CONSTRAINT ck_audit_action,
        DROP CONSTRAINT ck_audit_action_data,
        ADD CONSTRAINT ck_audit_action CHECK (action IN (
            'CREATE_DRAFT','UPDATE_DRAFT','DISCARD_DRAFT','PUBLISH','SAFETY_PUBLISH',
            'UNPUBLISH','SET_VISIBILITY','DELETE','PHOTO_CORRECT','PHOTO_BLOCK','PHOTO_REVIEW','PHOTO_RELEASE')),
        ADD CONSTRAINT ck_audit_action_data CHECK (
            (action IN ('CREATE_DRAFT','PUBLISH','SAFETY_PUBLISH') AND after_data IS NOT NULL) OR
            (action IN ('DELETE','DISCARD_DRAFT') AND before_data IS NOT NULL AND after_data IS NULL) OR
            (action IN ('UPDATE_DRAFT','UNPUBLISH','SET_VISIBILITY',
                'PHOTO_CORRECT','PHOTO_BLOCK','PHOTO_REVIEW','PHOTO_RELEASE')
                AND before_data IS NOT NULL AND after_data IS NOT NULL));

    -- 이관 시 이미 연결된 사진은 첫 관측 시각을 남긴다. 이후 연결 해제·재저장으로 덮어쓰지 않는다.
    UPDATE photo_asset a SET first_linked_at = CURRENT_TIMESTAMP
    WHERE EXISTS (SELECT FROM revision_photo p WHERE p.photo_asset_id = a.id);

    CREATE FUNCTION mark_photo_first_link() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, tripee, pg_temp AS $fn$
    BEGIN
        UPDATE photo_asset SET first_linked_at = CURRENT_TIMESTAMP
        WHERE id = NEW.photo_asset_id AND first_linked_at IS NULL;
        RETURN NULL;
    END;
    $fn$;
    REVOKE EXECUTE ON FUNCTION mark_photo_first_link() FROM PUBLIC;
    CREATE TRIGGER revision_photo_first_link AFTER INSERT OR UPDATE OF photo_asset_id ON revision_photo
        FOR EACH ROW EXECUTE FUNCTION mark_photo_first_link();

    -- 두 공개본에서 공통으로 쓰는 사진은 노출이 끊기지 않는다. 비공개·차단 중인 사진도 건드리지 않는다.
    CREATE FUNCTION record_city_photo_exposure() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, tripee, pg_temp AS $fn$
    BEGIN
        WITH previous AS (
            SELECT photo_asset_id FROM revision_photo
            WHERE OLD.visibility = 'PUBLIC' AND revision_id = OLD.published_revision_id
        ), current_photos AS (
            SELECT photo_asset_id FROM revision_photo
            WHERE NEW.visibility = 'PUBLIC' AND revision_id = NEW.published_revision_id
        )
        UPDATE photo_rights_evidence e
        SET last_public_end_at = CASE WHEN n.photo_asset_id IS NULL THEN statement_timestamp() END
        FROM previous p FULL JOIN current_photos n USING (photo_asset_id)
        JOIN photo_asset a ON a.id = COALESCE(p.photo_asset_id, n.photo_asset_id)
        WHERE (p.photo_asset_id IS NULL OR n.photo_asset_id IS NULL)
          AND a.city_id = NEW.id AND a.rights_checked_at IS NOT NULL AND a.blocked_at IS NULL
          AND e.photo_ref_id = a.id AND e.city_ref_id = NEW.id;
        RETURN NULL;
    END;
    $fn$;
    CREATE TRIGGER city_photo_exposure AFTER UPDATE OF visibility, published_revision_id ON city
        FOR EACH ROW WHEN (OLD.visibility IS DISTINCT FROM NEW.visibility OR
                           OLD.published_revision_id IS DISTINCT FROM NEW.published_revision_id)
        EXECUTE FUNCTION record_city_photo_exposure();

    CREATE FUNCTION record_photo_rights_exposure() RETURNS trigger
    LANGUAGE plpgsql SET search_path = pg_catalog, tripee, pg_temp AS $fn$
    BEGIN
        IF EXISTS (
            SELECT FROM city c JOIN revision_photo p ON p.revision_id = c.published_revision_id
            WHERE c.id = NEW.city_id AND c.visibility = 'PUBLIC' AND p.photo_asset_id = NEW.id
        ) THEN
            UPDATE photo_rights_evidence
            SET last_public_end_at = CASE WHEN NEW.blocked_at IS NOT NULL OR NEW.rights_checked_at IS NULL
                                          THEN statement_timestamp() END
            WHERE city_ref_id = NEW.city_id AND photo_ref_id = NEW.id;
        END IF;
        RETURN NULL;
    END;
    $fn$;
    CREATE TRIGGER photo_rights_exposure AFTER UPDATE OF blocked_at, rights_checked_at ON photo_asset
        FOR EACH ROW WHEN ((OLD.blocked_at IS NULL AND OLD.rights_checked_at IS NOT NULL)
                      <> (NEW.blocked_at IS NULL AND NEW.rights_checked_at IS NOT NULL))
        EXECUTE FUNCTION record_photo_rights_exposure();

    INSERT INTO schema_migration(version) VALUES (4);
END;
$migration$;
COMMIT;
