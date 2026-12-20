-- PR #15를 먼저 적용한 DB도 기존 재시도 횟수와 중지 상태를 유지한다.
-- 기존 대기 행을 보존하고 즉시 처리 가능하게 한다. NULL은 수동 점검 대상이다.
ALTER TABLE tripee.photo_cleanup_job
    ADD COLUMN IF NOT EXISTS failure_count integer NOT NULL DEFAULT 0 CHECK (failure_count >= 0),
    ADD COLUMN IF NOT EXISTS next_attempt_at timestamptz DEFAULT CURRENT_TIMESTAMP;
