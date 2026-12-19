-- 동시 실행해도 같은 역할을 한 번만 생성하도록 이 트랜잭션 안에서 직렬화함.
SELECT pg_advisory_xact_lock(hashtextextended('tripee_backend provisioning', 0));

DO $$
BEGIN
    IF EXISTS (
        SELECT FROM pg_roles
        WHERE rolname = 'tripee_backend'
          AND (shobj_description(oid, 'pg_authid') IS DISTINCT FROM 'TripeE local backend login'
               OR rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls)
    ) THEN
        RAISE EXCEPTION 'tripee_backend already exists with a different owner or role configuration';
    END IF;
END $$;

SELECT NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'tripee_backend') AS create_role \gset
\if :create_role
    \getenv app_password TRIPEE_DB_PASSWORD
    CREATE ROLE tripee_backend LOGIN PASSWORD :'app_password';
    COMMENT ON ROLE tripee_backend IS 'TripeE local backend login';
\endif

-- 공개 조회와 관리자 작업을 함께 처리하는 백엔드 전용 계정이다.
GRANT USAGE ON SCHEMA tripee TO tripee_backend;
GRANT SELECT ON tripee.safety_current_source TO tripee_backend;
GRANT SELECT, INSERT, UPDATE ON tripee.safety_source_check TO tripee_backend;
CREATE TABLE IF NOT EXISTS tripee.photo_cleanup_job (
    storage_key varchar(512) PRIMARY KEY,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
-- 기존 대기 행을 보존하고 즉시 처리 가능하게 한다. NULL은 수동 점검 대상이다.
ALTER TABLE tripee.photo_cleanup_job
    ADD COLUMN IF NOT EXISTS failure_count integer NOT NULL DEFAULT 0 CHECK (failure_count >= 0),
    ADD COLUMN IF NOT EXISTS next_attempt_at timestamptz DEFAULT CURRENT_TIMESTAMP;
GRANT SELECT, INSERT, DELETE ON tripee.photo_cleanup_job TO tripee_backend;
GRANT UPDATE (failure_count, next_attempt_at) ON tripee.photo_cleanup_job TO tripee_backend;

-- 관리자 인증 및 편집 작업에 필요한 권한임.
GRANT SELECT (id, login_id, display_name, password_hash, is_active)
    ON tripee.admin_account TO tripee_backend;
GRANT SELECT ON tripee.city_revision, tripee.content_source, tripee.source_document,
    tripee.safety_revision, tripee.safety_source TO tripee_backend;
GRANT SELECT (id, city_id, storage_key, original_key, large_key, original_sha256,
    uploaded_at, first_linked_at, source_kind, work_title, source_url, creator_name,
    license_name, license_url, usage_note, rights_checked_at, blocked_at, rights_version)
    ON tripee.photo_asset TO tripee_backend;
-- 기존 볼륨의 테이블 단위 INSERT도 회수한다. 등록·최초 연결 시각은 DB가 기록한다.
REVOKE INSERT, UPDATE (city_id) ON tripee.photo_asset FROM tripee_backend;
GRANT INSERT (city_id, storage_key, original_key, large_key, original_sha256,
    source_kind, work_title, source_url, creator_name, license_name, license_url, usage_note,
    rights_checked_at, blocked_at, rights_version)
    ON tripee.photo_asset TO tripee_backend;
GRANT UPDATE (storage_key, original_key, large_key, original_sha256, source_kind, work_title,
    source_url, creator_name, license_name, license_url, usage_note, rights_checked_at,
    blocked_at, rights_version) ON tripee.photo_asset TO tripee_backend;
GRANT USAGE ON SEQUENCE tripee.photo_asset_id_seq TO tripee_backend;
-- 보존 기한이 지난 증빙은 서버의 보류·노출 재검사 후 파일 정리 등록과 함께 삭제한다.
GRANT SELECT, INSERT, DELETE ON tripee.photo_rights_evidence TO tripee_backend;
GRANT UPDATE (last_public_end_at, retention_hold) ON tripee.photo_rights_evidence TO tripee_backend;
GRANT USAGE ON SEQUENCE tripee.photo_rights_evidence_id_seq TO tripee_backend;
GRANT INSERT, UPDATE ON tripee.city, tripee.city_revision TO tripee_backend;
GRANT INSERT ON tripee.audit_event TO tripee_backend;
GRANT SELECT ON tripee.audit_event TO tripee_backend;
GRANT INSERT ON tripee.source_document TO tripee_backend;
GRANT USAGE ON SEQUENCE tripee.source_document_id_seq TO tripee_backend;
GRANT INSERT, DELETE ON tripee.revision_tag, tripee.revision_photo,
    tripee.content_item, tripee.content_source TO tripee_backend;
GRANT UPDATE ON tripee.content_item TO tripee_backend;
GRANT INSERT, UPDATE ON tripee.safety_revision TO tripee_backend;
GRANT INSERT, DELETE ON tripee.safety_item, tripee.safety_source TO tripee_backend;
GRANT USAGE ON SEQUENCE tripee.safety_revision_id_seq, tripee.safety_item_id_seq TO tripee_backend;
GRANT DELETE ON tripee.city_revision, tripee.safety_revision, tripee.city, tripee.photo_asset TO tripee_backend;
GRANT USAGE ON SEQUENCE tripee.revision_photo_id_seq, tripee.content_item_id_seq TO tripee_backend;
GRANT USAGE ON SEQUENCE tripee.city_id_seq, tripee.city_revision_id_seq, tripee.audit_event_id_seq TO tripee_backend;
GRANT SELECT ON tripee.city, tripee.country, tripee.tag TO tripee_backend;
-- 국가 공지 게시 중 같은 국가 행의 경합을 직렬화함.
GRANT UPDATE (id) ON tripee.country TO tripee_backend;
GRANT SELECT, INSERT, UPDATE, DELETE ON tripee.city_edit_lock TO tripee_backend;

-- 공개 조회용 열 목록임. 앞에서 부여한 테이블 단위 권한은 그대로 유지됨.
GRANT SELECT (id, city_id, name_ko, name_en, latitude, longitude, tagline, published_at, edit_version)
    ON tripee.city_revision TO tripee_backend;
GRANT SELECT ON tripee.revision_tag, tripee.content_item, tripee.safety_item TO tripee_backend;
GRANT SELECT (id, revision_id, photo_asset_id, display_order, alt_text, caption, focus_x, focus_y)
    ON tripee.revision_photo TO tripee_backend;
GRANT SELECT (content_item_id, source_document_id, checked_at)
    ON tripee.content_source TO tripee_backend;
GRANT SELECT (id, url, title, publisher) ON tripee.source_document TO tripee_backend;
GRANT SELECT (id, review_state, published_at) ON tripee.safety_revision TO tripee_backend;
GRANT SELECT (safety_item_id, source_document_id, checked_at)
    ON tripee.safety_source TO tripee_backend;
