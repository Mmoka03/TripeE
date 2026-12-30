package com.tripee.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.testcontainers.containers.Container;

import static org.assertj.core.api.Assertions.assertThat;

/** 이전 사진 정리 대기열에 재시도 기능을 적용할 때 기존 작업과 앱 계정의 권한을 확인함. */
@Tag("postgres")
@EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
class PhotoCleanupProvisioningPostgresTest {
  /** V5 적용 후 권한 설정을 두 번 실행해도 기존 작업은 즉시 재시도할 수 있고 저장 키 수정은 금지되는지 확인함. */
  @Test
  void provisionTwicePreservesExistingQueueAndLimitsUpdatesToRetryFields() throws Exception {
    // 격리 컨테이너의 같은 연결에서 이전 구조로 교체하고 마지막에 모두 롤백한다.
    Container.ExecResult result = PostgresIntegrationTestBase.database().execInContainer(
        "psql", "-X", "-qAt", "-U", "postgres", "-d", "tripee", "-v", "ON_ERROR_STOP=1", "-c", """
        BEGIN;
        ALTER TABLE tripee.photo_cleanup_job RENAME TO original_queue;
        CREATE TABLE tripee.photo_cleanup_job (
          storage_key varchar(512) PRIMARY KEY, created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
        );
        INSERT INTO tripee.photo_cleanup_job(storage_key) VALUES ('existing');
        """, "-c", Files.readString(Path.of("db/migrations/V5__photo_cleanup_retry.sql")),
        "-f", "/tmp/provision.sql", "-f", "/tmp/provision.sql", "-c", """
        SET LOCAL ROLE tripee_backend;
        SELECT failure_count, next_attempt_at <= current_timestamp,
          has_column_privilege('tripee.photo_cleanup_job','failure_count','UPDATE'),
          has_column_privilege('tripee.photo_cleanup_job','next_attempt_at','UPDATE'),
          has_column_privilege('tripee.photo_cleanup_job','storage_key','UPDATE')
        FROM tripee.photo_cleanup_job WHERE storage_key='existing';
        ROLLBACK;
        """);
    assertThat(result.getExitCode()).as(result.getStderr()).isZero();
    assertThat(result.getStdout().strip()).endsWith("0|t|t|t|f");
  }
}
