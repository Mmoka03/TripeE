package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.PhotoCleanupRepository;
import com.tripee.backend.repository.admin.PhotoRepository;
import com.tripee.backend.service.admin.PhotoCleanupService;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 사진 메타데이터 저장과 공개본 연결 조건, 파일 정리 대기열의 처리 순서를 PostgreSQL에서 검증함. */
@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class PhotoRepositoryPostgresTest extends PostgresIntegrationTestBase {
  @Autowired PhotoRepository photos;
  @Autowired PhotoCleanupRepository cleanup;
  @Autowired AdminCityRepository cities;
  @Autowired JdbcClient jdbc;

  /** 선택 항목과 미검수 시각은 null로 남고 검수한 사진에는 DB 트랜잭션 시각이 기록되는지 확인함. */
  @Test
  void savesNullableMetadataAndUsesDatabaseTransactionTimeForConfirmation() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    PhotoRepository.PhotoAsset first = photos.insert(
        city, "unconfirmed.png", "https://example.org/a", null, null, null, null, false);
    PhotoRepository.PhotoAsset second = photos.insert(city, "confirmed.png", "https://example.org/b", "작가", "CC0",
        "https://example.org/license", "출처 확인", true);
    Instant dbTime = jdbc.sql("select current_timestamp").query(OffsetDateTime.class).single().toInstant();
    assertThat(first.rightsCheckedAt()).isNull();
    assertThat(first.creatorName()).isNull();
    assertThat(first.licenseName()).isNull();
    assertThat(second.rightsCheckedAt()).isEqualTo(dbTime);
    assertThat(second.imageUrl()).isEqualTo("/api/v1/media/photo-assets/" + second.id());
    assertThat(photos.list(city)).containsExactly(first, second);
    assertThat(photos.list(Long.MAX_VALUE)).isEmpty();
    assertThat(photos.storageKey(Long.MAX_VALUE, true)).isEmpty();
  }

  /** 현재 공개본에 연결된 사진만 일반 사용자에게 허용하고 다른 도시의 사진 연결은 DB가 거절하는지 확인함. */
  @Test
  void publicAccessRequiresPublishedLinkAndDatabaseRejectsCrossCityLinks() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, "교토", "Kyoto", "소개", BigDecimal.ZERO, BigDecimal.ZERO);
    PhotoRepository.PhotoAsset photo = photos.insert(
        ids.cityId(), "published.png", "https://example.org/a", null, "CC0", null, null, true);
    long id = Long.parseLong(photo.id());
    assertThat(photos.storageKey(id, true)).contains("published.png");
    assertThat(photos.storageKey(id, false)).isEmpty();
    jdbc.sql("insert into revision_photo(revision_id,photo_asset_id,display_order) values (:revision,:photo,1)")
        .param("revision", ids.draftRevisionId()).param("photo", id).update();
    assertThat(photos.storageKey(id, false)).isEmpty();
    RepositoryFixtures.publish(jdbc, ids.cityId(), ids.draftRevisionId());
    assertThat(photos.storageKey(id, false)).contains("published.png");
    PhotoRepository.PhotoAsset unlinked = photos.insert(
        ids.cityId(), "unlinked.png", "https://example.org/b", null, null, null, null, false);
    assertThat(photos.storageKey(Long.parseLong(unlinked.id()), false)).isEmpty();
    long otherCity = cities.create(1, 1, null, null, null, null, null).cityId();
    PhotoRepository.PhotoAsset foreign = photos.insert(
        otherCity, "other-city.png", "https://example.org/c", null, null, null, null, false);
    long foreignId = Long.parseLong(foreign.id());
    assertThat(photos.storageKey(foreignId, false)).isEmpty();
    assertThat(photos.storageKey(foreignId, true)).contains("other-city.png");
    cities.changeVisibility(ids.cityId(), 1, "PREPARING", cities.find(ids.cityId()));
    assertThat(photos.storageKey(id, false)).isEmpty();
    assertThat(photos.storageKey(id, true)).contains("published.png");
    // DB가 잘못된 소유 관계 자체를 거부함. 실패 후 테스트 트랜잭션은 롤백됨.
    assertThatThrownBy(() -> jdbc.sql("""
        insert into revision_photo(revision_id,photo_asset_id,display_order) values (:revision,:photo,2)
        """).param("revision", ids.draftRevisionId()).param("photo", foreignId).update())
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
        .hasMessageContaining("photo asset belongs to a different city");
  }

  /** 참조 중인 파일을 제외한 100건만 순서대로 가져오고 완료한 키만 대기열에서 제거하는지 확인함. */
  @Test
  void cleanupExcludesReferencedFilesLimitsBatchAndDeletesOnlyCompletedKey() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    photos.insert(city, "referenced.png", "https://example.org/a", null, null, null, null, false);
    jdbc.sql("insert into photo_cleanup_job(storage_key) values ('referenced.png')").update();
    jdbc.sql("""
        insert into photo_cleanup_job(storage_key,created_at)
        select 'pending-' || n || '.png', current_timestamp + n * interval '1 second'
        from generate_series(1,101) n
        """).update();
    List<String> batch = cleanup.pending();
    assertThat(batch).hasSize(100).startsWith("pending-1.png").endsWith("pending-100.png")
        .doesNotContain("referenced.png", "pending-101.png");
    cleanup.completed("pending-1.png");
    cleanup.completed("missing.png");
    assertThat(cleanup.pending()).hasSize(100).startsWith("pending-2.png").endsWith("pending-101.png");
    assertThat(jdbc.sql("select count(*) from photo_cleanup_job where storage_key='referenced.png'")
        .query(Integer.class).single()).isEqualTo(1);
  }

  /**
   * 앞선 100건의 실패가 다음 파일을 막지 않도록 재시도를 늦추고 8회 실패 시 자동 재시도를 멈추는지 확인함.
   *
   * @param root 정리 작업이 삭제를 시도할 파일을 준비하는 임시 저장소
   */
  @Test
  void hundredFailuresDoNotBlockLaterFileAndRetriesAreDeferred(
      @TempDir Path root) throws Exception {
    jdbc.sql("""
        INSERT INTO photo_cleanup_job(storage_key, created_at)
        SELECT 'job' || n, current_timestamp + n * interval '1 second' FROM generate_series(1,101) n
        """).update();
    for (int n = 1; n <= 100; n++) {
      Path folder = Files.createDirectory(root.resolve("job" + n));
      Files.createFile(folder.resolve("child"));
    }
    Path last = Files.createFile(root.resolve("job101"));
    PhotoCleanupService worker = new PhotoCleanupService(cleanup, root.toString());
    worker.cleanup();
    assertThat(last).exists();
    assertThat(cleanup.pending()).containsExactly("job101");
    worker.cleanup();
    assertThat(last).doesNotExist();
    assertThat(cleanup.pending()).isEmpty();
    assertThat(jdbc.sql("""
        SELECT count(*) FROM photo_cleanup_job WHERE failure_count=1 AND next_attempt_at > current_timestamp
        """).query(Integer.class).single()).isEqualTo(100);
    jdbc.sql("UPDATE photo_cleanup_job SET next_attempt_at=current_timestamp WHERE storage_key='job1'").update();
    assertThat(cleanup.pending()).containsExactly("job1");
    jdbc.sql("UPDATE photo_cleanup_job SET failure_count=7, next_attempt_at=current_timestamp WHERE storage_key='job2'").update();
    worker.cleanup();
    assertThat(jdbc.sql("""
        SELECT failure_count=2 AND next_attempt_at >= current_timestamp + interval '2 minutes'
        FROM photo_cleanup_job WHERE storage_key='job1'
        """).query(Boolean.class).single()).isTrue();
    assertThat(jdbc.sql("""
        SELECT failure_count=8 AND next_attempt_at IS NULL FROM photo_cleanup_job WHERE storage_key='job2'
        """).query(Boolean.class).single()).isTrue();
  }

  /**
   * 저장소를 벗어나는 키는 점검용으로 보존하되 다음 정리 대상에서는 제외하는지 확인함.
   *
   * @param root 안전한 삭제 범위와 경로 이탈을 판별할 임시 테스트 경로
   */
  @Test
  void unsafeKeysAreKeptForInspectionOutsideOfPendingBatch(
      @TempDir Path root) {
    jdbc.sql("INSERT INTO photo_cleanup_job(storage_key) VALUES ('../outside.png')").update();
    new PhotoCleanupService(cleanup, root.toString()).cleanup();
    assertThat(cleanup.pending()).isEmpty();
    assertThat(jdbc.sql("SELECT next_attempt_at IS NULL FROM photo_cleanup_job WHERE storage_key='../outside.png'")
        .query(Boolean.class).single()).isTrue();
  }
}
