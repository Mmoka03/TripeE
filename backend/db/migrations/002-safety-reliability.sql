-- 새 볼륨과 기존 개발 DB가 같은 변경을 적용함. 초기 DDL의 업무 데이터를 다시 생성하지 않음.
BEGIN;
SET LOCAL search_path = tripee, public;
SELECT pg_advisory_xact_lock(hashtextextended('tripee schema migrations', 0));
CREATE TABLE IF NOT EXISTS schema_migration (
    version integer PRIMARY KEY,
    applied_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

DO $migration$
BEGIN
    IF EXISTS (SELECT FROM schema_migration WHERE version = 2) THEN
        RETURN;
    END IF;

    ALTER TABLE source_document
        ADD COLUMN publisher_type varchar(16) NOT NULL DEFAULT 'UNKNOWN'
            CHECK (publisher_type IN ('GOVERNMENT','TOURISM','OPERATOR','MEDIA','INDIVIDUAL','OTHER','UNKNOWN')),
        ADD COLUMN channel varchar(12) NOT NULL DEFAULT 'UNKNOWN'
            CHECK (channel IN ('WEBSITE','SNS','OTHER','UNKNOWN')),
        ADD COLUMN source_published_at timestamptz;

    ALTER TABLE safety_item
        ADD COLUMN reliability_status varchar(12) NOT NULL DEFAULT 'ACTIVE'
            CHECK (reliability_status IN ('ACTIVE','RECHECKING','CONFLICT','ENDED')),
        ADD COLUMN conflict_summary varchar(2000)
            CHECK (conflict_summary IS NULL OR conflict_summary ~ '[^[:space:]]'),
        ADD COLUMN exception_reason varchar(2000)
            CHECK (exception_reason IS NULL OR exception_reason ~ '[^[:space:]]');
    ALTER TABLE safety_source ADD COLUMN evidence_excerpt varchar(4000)
        CHECK (evidence_excerpt IS NULL OR evidence_excerpt ~ '[^[:space:]]');

    ALTER TABLE safety_revision
        ALTER COLUMN city_id DROP NOT NULL,
        ADD COLUMN country_id bigint REFERENCES country(id) ON DELETE RESTRICT,
        ADD CONSTRAINT ck_safety_owner CHECK ((city_id IS NULL) <> (country_id IS NULL)),
        ADD CONSTRAINT uq_safety_country_id UNIQUE (country_id, id),
        ADD CONSTRAINT fk_safety_country_base FOREIGN KEY (country_id, base_revision_id)
            REFERENCES safety_revision(country_id, id) DEFERRABLE INITIALLY DEFERRED;
    CREATE INDEX ix_safety_country_published ON safety_revision(country_id,id DESC)
        WHERE country_id IS NOT NULL AND published_at IS NOT NULL;
    CREATE TRIGGER safety_stable_country BEFORE UPDATE ON safety_revision
        FOR EACH ROW EXECUTE FUNCTION prevent_identity_reassignment('country_id');
    CREATE TABLE safety_source_check (
        source_document_id bigint PRIMARY KEY REFERENCES source_document(id) ON DELETE CASCADE,
        slot_at timestamptz NOT NULL,
        checked_at timestamptz,
        outcome varchar(12) CHECK (outcome IN ('BASELINE','UNCHANGED','CHANGED','FAILED')),
        digest varchar(64),
        changed_at timestamptz
    );
    CREATE VIEW safety_current_source AS
        SELECT sr.city_id, country.code AS country_code, ss.source_document_id,
               ss.checked_at AS human_checked_at, i.effective_until
        FROM safety_source ss
        JOIN safety_item i ON i.id=ss.safety_item_id
        JOIN safety_revision sr ON sr.id=i.safety_revision_id
        LEFT JOIN city ON city.id=sr.city_id
        LEFT JOIN country ON country.id=sr.country_id
        WHERE i.reliability_status <> 'ENDED' AND ss.checked_at IS NOT NULL AND
              (city.published_safety_revision_id=sr.id OR
               (sr.country_id IS NOT NULL AND sr.id=(
                   SELECT max(r.id) FROM safety_revision r
                   WHERE r.country_id=sr.country_id AND r.published_at IS NOT NULL)));
    INSERT INTO schema_migration(version) VALUES (2);
END;
$migration$;
COMMIT;
