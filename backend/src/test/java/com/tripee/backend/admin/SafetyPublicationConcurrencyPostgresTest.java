package com.tripee.backend.admin;

import com.tripee.backend.PostgresFailureGuard;
import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.repository.admin.PhotoRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.service.admin.DraftService;
import com.tripee.backend.service.admin.EditLockService;
import com.tripee.backend.service.admin.SafetyService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 관리자 A가 일반 초안을 작성하는 동안 B가 긴급 안전정보를 게시해도 양쪽 작업을 잃지 않아야 함.
 * 도시 잠금 대기 전후로 게시 순서를 바꿔 오래된 버전으로 최신 안전정보를 덮어쓸 수 없는지 검증함.
 *
 * @see "docs/backend/api-v1.md §7 안전정보 독립 게시와 재검토"
 */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
class SafetyPublicationConcurrencyPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired AuditRepository audit;
  @Autowired PhotoRepository photos;
  @Autowired SourceRepository sources;
  @Autowired DraftService drafts;
  @Autowired SafetyService safety;
  @Autowired EditLockService locks;
  @Autowired TransactionTemplate transactions;
  @Autowired JdbcClient jdbc;
  @Autowired ObjectMapper json;

  private final MockHttpSession editor = PublicationFixtures.editor();
  private final MockHttpSession publisher = AdminTestSessions.authenticated("2", "B");
  private PostgresContention contention;
  private long city;
  private String lease, source;
  private JsonNode general;

  /** 안전정보를 수정하기 전 일반 초안을 저장해 이후에도 사진, 태그, 본문과 소개 문구가 유지되는지 비교함. */
  @BeforeEach
  void preparePublishableDraft() {
    contention = new PostgresContention(transactions, jdbc);
    city = cities.create(1, 1, null, null, null, null, null).cityId();
    lease = locks.acquire(city, 1, UUID.randomUUID(), editor).leaseToken();
    source = sources.create("https://example.org/review-" + city, "출처", "공공기관", "GOVERNMENT", "WEBSITE", null).id();
    String photo = photos.insert(city, "review-" + city + ".jpg", "https://example.org/photo",
        "A", "CC0", null, null, true).id();
    ObjectNode input = PublicationFixtures.draft(json, source, Long.parseLong(photo));
    input.withArray("tagIds").add(jdbc.sql("select id::text from tag where code='HISTORY'").query(String.class).single());
    general = drafts.replace(city, 1, lease, currentDraft().version(), input, editor).value();
  }

  /** 게시나 재검토 충돌 후에도 남아 있는 관리자 A의 편집권을 정리함. */
  @AfterEach
  void releaseLease() {
    locks.releaseSession(editor);
  }

  /**
   * 재검토가 잠금을 기다리는 동안 새 안전정보가 게시되면 이전 공개본을 기준으로 한 요청은 거절되어야 함.
   * 기존 초안을 유지한 채 최신 공개본을 다시 검토하면 저장할 수 있어야 함.
   */
  @Test
  void waitingReviewRejectsAnIntermediatePublicationAndCanRetryWithTheSameDraft() {
    Versioned<JsonNode> first = publishSafety("첫 게시");
    JsonNode draftBeforeReview = review(general, first.value(), "기존 안전 초안");
    Versioned<JsonNode> intermediate = publishSafety("검토한 게시본");
    List<JsonNode> priorAudit = audit.list(city, null, 10);
    ApiException conflict = contention.conflict(() -> publishSafety("검토 중 다시 변경"),
        () -> review(draftBeforeReview, intermediate.value(), "오래된 검토"));
    Versioned<JsonNode> latestSafety = safety.current(city);
    assertSafetyConflict(conflict, intermediate.value(), latestSafety.value(), "검토 중 다시 변경");
    assertThat(currentDraft().value()).isEqualTo(draftBeforeReview);
    List<JsonNode> events = audit.list(city, null, 10);
    assertThat(events.getFirst().get("action").asString()).isEqualTo("SAFETY_PUBLISH");
    // 성공한 독립 게시 한 건을 제외한 나머지를 비교해 실패한 재검토가 별도 이력을 남기지 않았는지 확인함.
    assertThat(events.subList(1, events.size())).isEqualTo(priorAudit);
    JsonNode retriedDraft = review(draftBeforeReview, latestSafety.value(), "최종 검토");
    assertThat(retriedDraft.get("baseSafetyRevisionId")).isEqualTo(latestSafety.value().get("revisionId"));
    assertThat(retriedDraft.at("/safetyDraft/items/0/title").asString()).isEqualTo("최종 검토");
    assertGeneralContent(retriedDraft);
    assertThat(safety.current(city)).isEqualTo(latestSafety);
  }

  /** 두 요청이 같은 초안 버전을 재검토하면 먼저 저장한 내용만 남고 편집 버전과 수정 이력은 한 번만 증가해야 함. */
  @Test
  void competingReviewsOfTheSameDraftAcceptOnlyTheFirstEdit() {
    JsonNode publishedSafetyData = publishSafety("공개본").value();
    List<JsonNode> history = audit.list(city, null, 10);
    long revisions = safetyRevisionCount();
    ApiException conflict = contention.conflict(() -> review(general, publishedSafetyData, "먼저 저장한 검토"),
        () -> review(general, publishedSafetyData, "중복 검토"));
    assertThat(conflict.status()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(conflict.code()).isEqualTo("DRAFT_VERSION_MISMATCH");
    JsonNode saved = currentDraft().value();
    assertThat(saved.at("/safetyDraft/items/0/title").asString()).isEqualTo("먼저 저장한 검토");
    assertThat(Long.parseLong(saved.get("editVersion").asString()))
        .isEqualTo(Long.parseLong(general.get("editVersion").asString()) + 1);
    assertGeneralContent(saved);
    assertThat(safetyRevisionCount()).isEqualTo(revisions + 1);
    List<JsonNode> events = audit.list(city, null, 10);
    assertThat(events).hasSize(history.size() + 1);
    assertThat(events.subList(1, events.size())).isEqualTo(history);
    assertThat(events.getFirst().get("action").asString()).isEqualTo("UPDATE_DRAFT");
    assertThat(safety.current(city).value()).isEqualTo(publishedSafetyData);
  }

  /**
   * 미리보기 통과 후 안전정보가 독립 게시되면 기존 안전 초안의 전체 게시를 차단하고 재검토 후 게시를 허용해야 함.
   */
  @Test
  void independentPublicationInvalidatesAnAlreadyApprovedPreview() {
    JsonNode baseSafetyData = publishSafety("검토 기준").value();
    JsonNode reviewed = review(general, baseSafetyData, "검토한 초안");
    ObjectNode expected = approvedPreview(reviewed);
    ApiException conflict = contention.conflict(() -> publishSafety("미리보기 이후 변경"),
        () -> drafts.publish(city, 1, lease, expected, editor));
    JsonNode latestSafetyData = safety.current(city).value();
    assertSafetyConflict(conflict, baseSafetyData, latestSafetyData, "미리보기 이후 변경");
    assertThat(currentDraft().value()).isEqualTo(reviewed);
    assertThat(cities.find(city).publishedRevisionId()).isNull();
    assertThat(actions()).doesNotContain("PUBLISH");

    JsonNode corrected = review(reviewed, latestSafetyData, "최신 정보 반영");
    assertGeneralContent(corrected);
    drafts.publish(city, 1, lease, approvedPreview(corrected), editor);
    assertThat(safety.current(city).value().at("/items/0/title").asString()).isEqualTo("최신 정보 반영");
    assertThat(actions()).containsOnlyOnce("PUBLISH");
  }

  /** 전체 게시가 먼저 끝나면 이전 ETag로 대기하던 독립 게시가 거절되고 먼저 게시한 안전정보가 유지되어야 함. */
  @Test
  void waitingIndependentPublicationCannotOverwriteNewlyPublishedReviewedSafety() {
    Versioned<JsonNode> baseSafety = publishSafety("기존 공개본");
    JsonNode reviewed = review(general, baseSafety.value(), "전체 게시에 포함한 안전정보");
    ObjectNode expected = approvedPreview(reviewed);
    ApiException conflict = contention.conflict(() -> drafts.publish(city, 1, lease, expected, editor),
        () -> safety.publish(city, 2, baseSafety.version(), notice("뒤늦은 게시"), publisher));
    assertThat(conflict.status()).isEqualTo(HttpStatus.PRECONDITION_FAILED);
    assertThat(conflict.code()).isEqualTo("SAFETY_VERSION_MISMATCH");
    JsonNode current = safety.current(city).value();
    assertThat(current.get("revisionId")).isEqualTo(reviewed.at("/safetyDraft/revisionId"));
    assertThat(current.at("/items/0/title").asString()).isEqualTo("전체 게시에 포함한 안전정보");
    assertThat(current.at("/publishedBy/id").asString()).isEqualTo("1");
    assertThat(safetyRevisionCount()).isEqualTo(2);
    assertThat(actions()).containsOnlyOnce("PUBLISH", "SAFETY_PUBLISH");
  }

  /** 일반 콘텐츠만 게시할 때는 직전에 독립 게시된 안전정보를 사용하고 감사 스냅샷에도 원래 게시자를 남겨야 함. */
  @Test
  void generalOnlyPublicationUsesTheNewSafetyAndArchivesItsOriginalAuthor() throws Exception {
    publishSafety("미리보기 기준");
    ObjectNode expected = approvedPreview(general);
    DraftService.Published publication = contention.run(() -> publishSafety("최신 안전정보"),
        () -> drafts.publish(city, 1, lease, expected, editor));
    JsonNode current = safety.current(city).value();
    assertThat(current.at("/items/0/title").asString()).isEqualTo("최신 안전정보");
    assertThat(current.at("/publishedBy/id").asString()).isEqualTo("2");
    // 전체 게시 당시의 감사 기록을 따로 읽어 최신 안전정보와 독립 게시자의 ID가 함께 보존되는지 확인함.
    JsonNode snapshot = audit.historicalPublication(city, publication.revisionId()).orElseThrow().get("snapshot");
    assertThat(snapshot.get("safety")).isEqualTo(current);
    assertGeneralContent(snapshot.get("draft"));
    assertThat(safetyRevisionCount()).isEqualTo(2);
    assertThat(actions()).containsExactly("PUBLISH", "SAFETY_PUBLISH", "SAFETY_PUBLISH", "UPDATE_DRAFT", "CREATE_DRAFT");
  }

  /**
   * 독립 게시의 감사 기록이 실패하면 공개본과 검토 중인 초안이 유지되고 새 리비전이 남지 않아야 함.
   * 같은 ETag로 재시도하면 새 공개본과 이를 가리키는 감사 이력이 한 건씩 추가되어야 함.
   */
  @Test
  @EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
  void independentAuditFailureRollsBackSafetyBeforeRetryWithOriginalEtag() {
    Versioned<JsonNode> previousSafety = publishSafety("기존 공개본");
    JsonNode reviewed = review(general, previousSafety.value(), "보존할 초안");
    List<JsonNode> events = audit.list(city, null, 10);
    long revisions = safetyRevisionCount();
    PostgresFailureGuard.rejectAudit(city, "SAFETY_PUBLISH",
        () -> safety.publish(city, 2, previousSafety.version(), notice("저장 실패"), publisher));
    assertThat(safety.current(city)).isEqualTo(previousSafety);
    assertThat(currentDraft().value()).isEqualTo(reviewed);
    assertThat(safetyRevisionCount()).isEqualTo(revisions);
    assertThat(audit.list(city, null, 10)).isEqualTo(events);
    Versioned<JsonNode> retriedSafety = safety.publish(city, 2, previousSafety.version(), notice("재시도 성공"), publisher);
    assertThat(safety.current(city)).isEqualTo(retriedSafety);
    assertThat(retriedSafety.value().at("/items/0/title").asString()).isEqualTo("재시도 성공");
    assertThat(currentDraft().value()).isEqualTo(reviewed);
    assertThat(safetyRevisionCount()).isEqualTo(revisions + 1);
    List<JsonNode> history = audit.list(city, null, 10);
    assertThat(history).hasSize(events.size() + 1);
    assertThat(history.subList(1, history.size())).isEqualTo(events);
    assertThat(history.getFirst().get("action").asString()).isEqualTo("SAFETY_PUBLISH");
    assertThat(history.getFirst().get("safetyRevisionRefId")).isEqualTo(retriedSafety.value().get("revisionId"));
  }

  /**
   * 안전 초안을 최신 공개본에 맞춰 재검토하다 감사 기록에 실패하면 기존 기준 버전과 검토 내용이 함께 복구되어야 함.
   * 같은 초안으로 재시도하면 공개본은 유지되고 변경 전후를 담은 수정 이력만 한 건 추가되어야 함.
   */
  @Test
  @EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
  void failedReviewAuditRestoresDraftAndAllowsRetryAgainstLatestSafety() {
    JsonNode original = publishSafety("이전 공개본").value();
    review(general, original, "보존할 검토 내용");
    Versioned<JsonNode> before = currentDraft();
    Versioned<JsonNode> latest = publishSafety("새 공개본");
    List<JsonNode> history = audit.list(city, null, 10);
    long revisions = safetyRevisionCount();

    PostgresFailureGuard.rejectAudit(city, "UPDATE_DRAFT",
        () -> review(before.value(), latest.value(), "재검토 완료"));
    assertThat(currentDraft()).isEqualTo(before);
    assertThat(safety.current(city)).isEqualTo(latest);
    assertThat(safetyRevisionCount()).isEqualTo(revisions);
    assertThat(audit.list(city, null, 10)).isEqualTo(history);

    JsonNode retried = review(before.value(), latest.value(), "재검토 완료");
    assertThat(currentDraft().value()).isEqualTo(retried);
    assertThat(retried.get("baseSafetyRevisionId")).isEqualTo(latest.value().get("revisionId"));
    assertThat(retried.at("/safetyDraft/items/0/title").asString()).isEqualTo("재검토 완료");
    assertThat(retried.get("editVersion").asLong()).isEqualTo(before.value().get("editVersion").asLong() + 1);
    assertGeneralContent(retried);
    assertThat(safety.current(city)).isEqualTo(latest);
    assertThat(safetyRevisionCount()).isEqualTo(revisions);
    List<JsonNode> events = audit.list(city, null, 10);
    assertThat(events).hasSize(history.size() + 1);
    assertThat(events.subList(1, events.size())).isEqualTo(history);
    JsonNode event = audit.find(events.getFirst().get("id").asLong()).orElseThrow();
    assertThat(event.get("action").asString()).isEqualTo("UPDATE_DRAFT");
    assertThat(event.get("beforeData")).isEqualTo(before.value());
    assertThat(event.get("afterData")).isEqualTo(retried);
  }

  /**
   * 경합 전후 일반 초안의 내용과 버전을 비교하기 위해 현재 편집권으로 조회함.
   *
   * @return 초안 전체 내용과 해당 시점의 ETag
   */
  private Versioned<JsonNode> currentDraft() {
    return drafts.find(city, 1, lease, editor);
  }

  /**
   * 관리자 B가 최신 ETag로 안전정보를 독립 게시해 일반 초안과 기준 시점이 달라지게 함.
   *
   * @param title 새 공개본을 구분할 안전 공지 제목
   * @return 게시가 확정된 안전정보와 변경된 안전정보 ETag
   */
  private Versioned<JsonNode> publishSafety(String title) {
    return safety.publish(city, 2, safety.current(city).version(), notice(title), publisher);
  }

  /**
   * 제목으로 게시 버전을 구분할 수 있도록 같은 출처와 조건을 사용하는 안전정보 입력을 생성함.
   *
   * @param title 다른 안전 버전과 구분할 공지 제목
   * @return 공식 경보 미발령과 확인할 근거 한 건을 담은 안전정보 입력
   */
  private ObjectNode notice(String title) {
    ObjectNode input = (ObjectNode) json.readTree("""
        {"reviewState":"CHECKED","items":[{"kind":"OFFICIAL_ADVISORY","assessment":"NOT_ISSUED",
         "officialLevel":null,"scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","title":"제목","body":"본문","displayOrder":1,
         "effectiveFrom":"2026-04-01T00:00:00Z","effectiveUntil":null,
         "sources":[{"sourceDocumentId":"%s","evidenceNote":"근거","reviewAction":"CONFIRM"}]}]}
        """.formatted(source));
    ((ObjectNode) input.at("/items/0")).put("title", title);
    return input;
  }

  /**
   * 저장 당시의 초안 버전과 실제로 검토한 공개 안전정보 ID를 함께 보내 두 종류의 충돌을 구분함.
   *
   * @param draft 관리자 A가 편집한 초안 버전의 본문
   * @param published 재검토 시 확인한 공개 안전정보
   * @param title 재검토 결과에 기록할 제목
   * @return 검토 기준과 편집 버전이 갱신된 초안 본문
   */
  private JsonNode review(JsonNode draft, JsonNode published, String title) {
    ObjectNode input = PublicationFixtures.expectedVersion(json, draft);
    input.set("reviewedPublicSafetyRevisionId", published.get("revisionId"));
    input.set("safety", notice(title));
    return drafts.reviewSafety(city, 1, lease, input, editor).value();
  }

  /**
   * 현재 게시 가능한 초안의 버전을 보관해 미리보기 이후 독립 게시가 발생하는 상황에 사용함.
   *
   * @param draft 게시 조건을 평가할 저장된 초안
   * @return 이후 게시 요청에 사용할 미리보기 시점의 초안 ID와 편집 버전
   */
  private ObjectNode approvedPreview(JsonNode draft) {
    ObjectNode expected = PublicationFixtures.expectedVersion(json, draft);
    assertThat(drafts.preview(city, 1, lease, expected, editor).canPublish()).isTrue();
    return expected;
  }

  /**
   * 충돌 응답의 두 버전과 실제 공개본에 남은 관리자 B의 게시 내용 및 게시자를 확인함.
   *
   * @param failure 이전 안전 버전에 근거한 요청에서 발생한 API 예외
   * @param expected 요청의 기준이었던 안전정보
   * @param current 경합 이후 현재 공개된 안전정보
   * @param title 남아 있어야 할 관리자 B의 공지 제목
   */
  private void assertSafetyConflict(ApiException failure, JsonNode expected, JsonNode current, String title) {
    assertThat(current.at("/items/0/title").asString()).isEqualTo(title);
    assertThat(current.at("/publishedBy/id").asString()).isEqualTo("2");
    assertThat(current.get("revisionId")).isNotEqualTo(expected.get("revisionId"));
    assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(failure.code()).isEqualTo("SAFETY_CHANGED");
    assertThat(failure.context()).containsEntry("expectedSafetyRevisionId", expected.get("revisionId").asString())
        .containsEntry("currentSafetyRevisionId", current.get("revisionId").asString());
  }

  /**
   * 안전정보만 갱신하는 동안 일반 콘텐츠와 연결된 태그 및 사진이 바뀌지 않았는지 비교함.
   *
   * @param saved 안전정보 변경 후 원래 일반 초안과 대조할 저장 결과
   */
  private void assertGeneralContent(JsonNode saved) {
    for (String field : List.of("nameKo", "nameEn", "coordinates", "tagline", "tagIds", "photos", "contentItems")) {
      assertThat(saved.get(field)).as(field).isEqualTo(general.get(field));
    }
  }

  /**
   * 게시와 재검토에 실패한 작업의 감사 이벤트가 남지 않는지 확인하도록 작업 코드를 조회함.
   *
   * @return 최근 감사 이벤트 최대 열 건의 작업 코드 목록
   */
  private List<String> actions() {
    return audit.list(city, null, 10).stream().map(event -> event.get("action").asString()).toList();
  }

  /**
   * 게시 실패로 생성된 리비전이 남아 있는지 확인하기 위해 미게시 리비전까지 포함해 집계함.
   *
   * @return 테스트 도시의 전체 안전정보 리비전 수
   */
  private long safetyRevisionCount() {
    return jdbc.sql("select count(*) from safety_revision where city_id=?").param(city).query(Long.class).single();
  }
}
