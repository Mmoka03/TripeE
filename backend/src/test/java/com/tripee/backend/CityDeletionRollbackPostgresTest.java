package com.tripee.backend;

import com.tripee.backend.admin.PublicationFixtures;
import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import com.tripee.backend.repository.admin.jdbc.PhotoRightsRepository;
import com.tripee.backend.service.admin.AdminCityService;
import com.tripee.backend.service.admin.EditLockService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 도시 삭제 실패 후 잘못된 삭제 이력이 남거나 사용 중인 사진이 삭제되는 상황을 방지하기 위한 테스트임.
 * 삭제 단계별로 실패를 유도해 도시 데이터, 감사 이력과 파일 정리 요청이 함께 롤백되는지 검증함.
 *
 * @see "docs/backend/api-v1.md §10 동시성·재시도·일관성"
 */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
class CityDeletionRollbackPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityService admin;
  @Autowired AdminCityRepository cities;
  @Autowired AuditRepository audit;
  @Autowired DraftRepository drafts;
  @Autowired SafetyRepository safety;
  @Autowired PhotoRightsRepository photos;
  @Autowired EditLockService locks;
  @Autowired TransactionTemplate transactions;
  @Autowired JdbcClient jdbc;
  @Autowired ObjectMapper json;

  /** 삭제 트랜잭션 안에서 실패를 주입할 단계와 실제 커밋 단계의 실패를 구분함. */
  enum Failure { AUDIT_INSERT, CLEANUP_INSERT, CITY_DELETE, COMMIT }

  /**
   * 감사 기록, 정리 요청 등록, 도시 삭제, 커밋 시점에 각각 실패를 재현함.
   * 커밋 시점의 제약조건 위반까지 확인하려고 서비스가 직접 트랜잭션을 종료하도록 함.
   * 같은 편집권과 ETag로 재시도하면 삭제 이력과 정리 요청이 한 번씩만 남고 증빙은 보존되어야 함.
   *
   * @param failure 감사 이력 추가, 파일 정리 등록, 도시 삭제 또는 커밋 중 실패를 재현할 지점
   */
  @ParameterizedTest
  @EnumSource(Failure.class)
  void failedDeletionPreservesPublishedCityDraftAuditAndLeaseUntilRetry(Failure failure) {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, "교토", "Kyoto", "소개", BigDecimal.ONE, BigDecimal.ONE);
    long city = ids.cityId();
    String id = Long.toString(city);
    String key = "rollback-" + city + ".jpg";
    long photo = publishAndCopyDraft(ids, key);
    MockHttpSession session = PublicationFixtures.editor();
    EditLockService.Lease lease = locks.acquire(city, 1, UUID.randomUUID(), session);
    Versioned<City> before = admin.find(id);
    JsonNode draft = drafts.find(city).orElseThrow();
    JsonNode publishedSafety = safety.current(city).orElseThrow();
    List<PhotoRightsRepository.Evidence> evidence = photos.evidence(city, photo);
    List<JsonNode> history = audit.list(city, null, 10);
    JsonNode snapshot = audit.historicalPublication(city, ids.draftRevisionId()).orElseThrow();
    assertThat(evidence).singleElement().satisfies(proof -> {
      assertThat(proof.lastPublicEndAt()).isNull();
      assertThat(proof.retentionHold()).isFalse();
    });
    assertThat(queuedKeys(key)).isEmpty();

    Runnable delete = () -> admin.delete(id, lease.leaseToken(), before.version(), 1, session);
    switch (failure) {
      case AUDIT_INSERT -> PostgresFailureGuard.rejectAudit(city, "DELETE", delete);
      case CLEANUP_INSERT -> PostgresFailureGuard.rejectCleanup("display/" + key, delete);
      case CITY_DELETE, COMMIT -> PostgresFailureGuard.rejectCityDelete(city, failure == Failure.COMMIT, delete);
    }

    assertThat(admin.find(id)).isEqualTo(before);
    assertThat(drafts.find(city)).contains(draft);
    assertThat(safety.current(city)).contains(publishedSafety);
    assertThat(photos.find(city, photo).orElseThrow().publiclyVisible()).isTrue();
    assertThat(photos.evidence(city, photo)).isEqualTo(evidence);
    assertThat(audit.list(city, null, 10)).isEqualTo(history);
    assertThat(audit.historicalPublication(city, ids.draftRevisionId())).contains(snapshot);
    // pending()은 참조 중인 키를 숨기므로 대기열 테이블을 직접 확인함.
    assertThat(queuedKeys(key)).isEmpty();

    // 실패 재현은 서비스가 직접 커밋함. 성공 재시도에서만 예약 작업보다 먼저 이 도시의 키를 회수함.
    List<String> queued = transactions.execute(status -> {
      delete.run();
      return jdbc.sql("delete from photo_cleanup_job where storage_key in (:keys) returning storage_key")
          .param("keys", fileKeys(key)).query(String.class).list();
    });
    assertThat(jdbc.sql("select count(*) from city where id=?").param(city).query(Long.class).single()).isZero();
    assertThat(queued).containsExactlyInAnyOrder("display/" + key, "large/" + key, "originals/" + key);
    PhotoRightsRepository.Evidence proof = evidence.getFirst();
    assertThat(photos.evidence(city, photo)).singleElement().satisfies(retained -> {
      assertThat(retained.lastPublicEndAt()).isNotNull();
      assertThat(retained).usingRecursiveComparison().ignoringFields("lastPublicEndAt").isEqualTo(proof);
    });
    assertThat(photos.evidenceKey(city, photo, Long.parseLong(proof.id()))).contains("evidence/" + key);
    List<JsonNode> events = audit.list(city, null, 10);
    assertThat(events).hasSize(history.size() + 1);
    assertThat(events.subList(1, events.size())).isEqualTo(history);
    JsonNode deleted = audit.find(events.getFirst().get("id").asLong()).orElseThrow();
    assertThat(deleted.get("action").asString()).isEqualTo("DELETE");
    assertDeletionSnapshot(deleted.get("beforeData"), before.value(), photo, key);
  }

  /**
   * 삭제 이력에 게시본과 초안의 본문·사진 연결이 모두 남고 비공개 정보는 제외되는지 확인함.
   *
   * @param snapshot 삭제 이벤트의 변경 전 데이터
   * @param city 삭제 직전의 게시본과 초안 ID가 담긴 도시
   * @param photo 두 버전이 공유하는 사진 ID
   * @param key 이력에 노출되지 않아야 할 파일 이름
   */
  private void assertDeletionSnapshot(JsonNode snapshot, City city, long photo, String key) {
    assertThat(snapshot.at("/city/id").asLong()).isEqualTo(Long.parseLong(city.id()));
    long publishedId = Long.parseLong(city.publishedRevisionId());
    long draftId = Long.parseLong(city.draftRevisionId());
    assertThat(snapshot.get("revisions").values()).extracting(revision -> revision.get("id").asLong())
        .containsExactlyInAnyOrder(publishedId, draftId);
    assertThat(snapshot.get("contentItems").values())
        .allSatisfy(item -> {
          assertThat(item.get("kind").asString()).isEqualTo("ARRIVAL");
          long revision = item.get("revision_id").asLong();
          assertThat(item.get("body").asString()).isEqualTo(revision == publishedId ? "교통" : "미게시 교통");
        })
        .extracting(item -> item.get("revision_id").asLong())
        .containsExactlyInAnyOrder(publishedId, draftId);
    assertThat(snapshot.get("photos").values()).singleElement().satisfies(asset -> {
      assertThat(asset.get("id").asLong()).isEqualTo(photo);
      assertThat(asset.get("creator_name").asString()).isEqualTo("A");
      assertThat(asset.hasNonNull("rights_checked_at")).isTrue();
    });
    // 연결된 리비전 ID는 보존하되 비공개 경로, 권리 메모, 원본 해시는 삭제 이력에서 제외함.
    assertThat(snapshot.get("photoLinks").values())
        .allSatisfy(link -> assertThat(link.get("photo_asset_id").asLong()).isEqualTo(photo))
        .extracting(link -> link.get("revision_id").asLong())
        .containsExactlyInAnyOrder(publishedId, draftId);
    assertThat(snapshot.toString()).doesNotContain(key, "원본 보유", "a".repeat(64));
  }

  /**
   * 한 사진을 공개본과 새 초안에서 함께 사용하도록 구성해 어느 한쪽의 연결만 누락돼도 감지할 수 있게 함.
   *
   * @param ids 생성한 도시와 최초 초안의 ID
   * @param key 이미지와 증빙의 공통 파일 이름
   * @return 게시본과 복사한 초안이 함께 참조하는 사진 ID
   */
  private long publishAndCopyDraft(AdminCityRepository.CreatedCityIds ids, String key) {
    long city = ids.cityId();
    return transactions.execute(status -> {
      JsonNode rights = json.readTree("""
          {"sourceKind":"SELF","creatorName":"A","usageNote":"원본 보유"}
          """);
      long photo = photos.register(city, "display/" + key, "large/" + key, "originals/" + key,
          "a".repeat(64), rights);
      photos.recordEvidence(city, photo, 1, rights, "evidence/" + key);
      jdbc.sql("insert into revision_photo(revision_id,photo_asset_id,display_order,alt_text) values (?,?,1,'사진')")
          .params(ids.draftRevisionId(), photo).update();
      jdbc.sql("insert into content_item(revision_id,kind,body,display_order) values (?,'ARRIVAL','교통',1)")
          .param(ids.draftRevisionId()).update();
      drafts.publish(city, 1, drafts.find(city).orElseThrow(), safety.current(city).orElseThrow());
      drafts.create(city, 1);
      // 같은 리비전 ID 목록을 유지한 채 초안 본문만 게시본으로 덮는 오류도 구분함.
      int updated = jdbc.sql("""
          update content_item set body='미게시 교통'
          where revision_id=(select draft_revision_id from city where id=?)
          """).param(city).update();
      assertThat(updated).isEqualTo(1);
      return photo;
    });
  }

  /**
   * 삭제 대상 이미지 세 종류와 보존할 증빙 키까지 포함해 잘못 등록된 정리 요청도 찾을 수 있게 함.
   *
   * @param key 검사할 사진의 파일 이름
   * @return 패널용·확대용·원본·증빙의 저장 키 네 개
   */
  private static List<String> fileKeys(String key) {
    return List.of("display/" + key, "large/" + key, "originals/" + key, "evidence/" + key);
  }

  /**
   * 참조 여부와 관계없이 테스트 사진의 정리 요청을 대기열에서 직접 찾음.
   *
   * @param key 이번 삭제에 사용한 파일 이름
   * @return 실제로 등록된 저장 키 목록으로, 롤백 후에는 비어 있어야 함
   */
  private List<String> queuedKeys(String key) {
    return jdbc.sql("select storage_key from photo_cleanup_job where storage_key in (:keys)")
        .param("keys", fileKeys(key))
        .query(String.class).list();
  }
}
