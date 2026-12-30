package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.PhotoCleanupRepository;
import com.tripee.backend.repository.admin.jdbc.PhotoRetentionRepository;
import com.tripee.backend.repository.admin.jdbc.PhotoRetentionRepository.Ref;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository;
import java.math.BigDecimal;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 사진의 연결 상태와 검수 증빙의 보존 조건을 실제 삭제 직전까지 적용하는지 확인함. */
@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class PhotoRetentionPostgresTest extends PostgresIntegrationTestBase {
  @Autowired PhotoRetentionRepository retention;
  @Autowired PhotoRightsRepository photos;
  @Autowired PhotoCleanupRepository jobs;
  @Autowired AdminCityRepository cities;
  @Autowired JdbcClient jdbc;
  @Autowired ObjectMapper json;

  /** 보존 보류를 해제한 뒤에도 노출 종료일을 모르거나 보존 기한이 남은 증빙은 삭제 대기열에서 제외되는지 확인함. */
  @Test
  void skipsUnknownEndDatesAndHeldEvidenceAndRechecksAfterCityAndPhotoAreGone() {
    long city = 88001;
    long photo = 88002;
    Ref ref = new Ref(city, photo);
    jdbc.sql("""
        insert into photo_rights_evidence(city_ref_id,photo_ref_id,checked_by,rights_snapshot,
          evidence_key,last_public_end_at) values
          (88001,88002,1,'{}','evidence/old.png',now()-interval '31 days'),
          (88001,88002,2,'{}','evidence/unknown.png',null),
          (88001,88002,2,'{}','evidence/recent.png',now()-interval '29 days')
        """).update();
    assertThat(retention.expired(0)).isEmpty();
    retention.removeExpired(ref, 0);
    assertThat(retention.expired(30)).contains(ref);
    // 후보 조회와 실제 삭제 사이에 보존 보류가 걸리는 상황을 재현함.
    photos.hold(city, photo, true);
    retention.removeExpired(ref, 30);
    assertThat(photos.evidence(city, photo)).hasSize(3);
    assertThat(retention.expired(30)).doesNotContain(ref);
    photos.hold(city, photo, false);
    retention.removeExpired(ref, 30);
    assertThat(photos.evidence(city, photo)).hasSize(2);
    assertThat(jobs.pending()).contains("evidence/old.png")
        .doesNotContain("evidence/unknown.png", "evidence/recent.png");
    assertThat(retention.expired(30)).doesNotContain(ref);
  }

  /** 오래된 정리 후보를 다시 처리해도 새 사진과 공개 중인 사진의 원본, 변환본, 증빙은 보호되는지 검증함. */
  @Test
  void preservesFreshUploadLinkedPhotoAndActiveEvidenceEvenWithStaleCleanupCandidates() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, "교토", "Kyoto", "소개", BigDecimal.ZERO, BigDecimal.ZERO);
    long city = ids.cityId();
    JsonNode rights = json.readTree("""
        {"sourceKind":"SELF","creatorName":"A","usageNote":"원본 보유"}
        """);
    long photo = photos.register(city, "display/one.jpg", "large/one.jpg", "originals/one", "a".repeat(64), rights);
    photos.recordEvidence(city, photo, 1, rights, "evidence/one.png");
    Ref ref = new Ref(city, photo);
    assertThat(retention.unlinked()).doesNotContain(ref);
    retention.removeUnlinked(ref);
    assertThat(photos.find(city, photo)).isPresent();
    assertThat(photos.find(city, photo).orElseThrow().duplicate()).isFalse();
    photos.register(city, "display/two.jpg", "large/two.jpg", "originals/two", "a".repeat(64), rights);
    assertThat(photos.find(city, photo).orElseThrow().duplicate()).isTrue();
    jdbc.sql("insert into revision_photo(revision_id,photo_asset_id,display_order) values (?,?,1)")
        .params(ids.draftRevisionId(), photo).update();
    RepositoryFixtures.publish(jdbc, city, ids.draftRevisionId());
    // 기산일만 보면 이미 만료된 증빙도 사진이 다시 공개된 상태라면 삭제를 막아야 함.
    jdbc.sql("update photo_rights_evidence set last_public_end_at=now()-interval '31 days' where photo_ref_id=?")
        .param(photo).update();
    assertThat(retention.expired(30)).doesNotContain(ref);
    retention.removeExpired(ref, 30);
    retention.removeUnlinked(ref);
    assertThat(photos.evidence(city, photo)).hasSize(1);
    assertThat(photos.find(city, photo).orElseThrow().publiclyVisible()).isTrue();
    jdbc.sql("""
        insert into photo_cleanup_job(storage_key) values
        ('originals/one'),('display/one.jpg'),('large/one.jpg'),('evidence/one.png')
        """).update();
    assertThat(jobs.pending()).doesNotContain("originals/one", "display/one.jpg", "large/one.jpg", "evidence/one.png");
  }
}
