package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.EditLockRepository;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** 임시 PostgreSQL 테이블에서 도시 편집 잠금의 저장, 갱신과 조건부 해제를 검증함. */
@Tag("repository")
@Tag("postgres")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
@Sql(statements = {
    "CREATE TEMP TABLE city AS SELECT id FROM tripee.city WITH NO DATA",
    "CREATE UNIQUE INDEX ON pg_temp.city (id)",
    "CREATE TEMP TABLE admin_account AS SELECT id, display_name FROM tripee.admin_account WITH NO DATA",
    "CREATE TEMP TABLE city_edit_lock AS SELECT * FROM tripee.city_edit_lock WITH NO DATA",
    "CREATE UNIQUE INDEX ON pg_temp.city_edit_lock (city_id)",
    "INSERT INTO pg_temp.city VALUES (1)",
    "INSERT INTO pg_temp.admin_account VALUES (7, 'A')"
})
class EditLockRepositoryPostgresTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired EditLockRepository locks;

  /** 소유자와 편집기 ID를 저장하고 갱신 시점부터 5분간 잠금을 유지하며 토큰 해시가 일치할 때만 삭제하는지 확인함. */
  @Test
  void storesAndReleasesTheHashedLeaseUsingServerTimestamps() {
    UUID editor = UUID.randomUUID();
    Instant now = Instant.parse("2026-11-19T00:00:00Z");
    locks.lockCity(1);
    locks.save(1, 7, editor, "a".repeat(64), now);
    assertThat(locks.find(1)).get().satisfies(lock -> {
      assertThat(lock.actorId()).isEqualTo(7);
      assertThat(lock.editorId()).isEqualTo(editor);
      assertThat(lock.expiresAt()).isEqualTo(now.plusSeconds(300));
    });
    locks.renew(1, now.plusSeconds(60));
    assertThat(locks.find(1).orElseThrow().expiresAt()).isEqualTo(now.plusSeconds(360));
    locks.deleteIfTokenMatches(1, "b".repeat(64));
    assertThat(locks.find(1)).isPresent();
    locks.deleteIfTokenMatches(1, "a".repeat(64));
    assertThat(locks.find(1)).isEmpty();
  }
}
