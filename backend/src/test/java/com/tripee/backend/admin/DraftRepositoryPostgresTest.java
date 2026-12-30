package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import java.math.BigDecimal;
import java.util.List;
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
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.*;

/** PostgreSQL에서 초안 복사와 저장, 폐기 및 게시에 따른 출처 확인 기록과 감사 이력의 변화를 검증함. */
@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class DraftRepositoryPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired JdbcClient jdbc;
  @Autowired DraftRepository drafts;
  @Autowired SafetyRepository safety;
  @Autowired SourceRepository sources;
  @Autowired ObjectMapper json;

  /** 게시본에서 복사한 경험의 삽화가 유지되고 콘텐츠 종류를 바꾸면 복사본에서만 삽화가 제거되는지 확인함. */
  @Test
  void copiedExperienceKeepsItsIllustrationUntilItChangesKind() {
    long city = cities.create(1, 1, "교토", "Kyoto", "여행",
        java.math.BigDecimal.valueOf(35), java.math.BigDecimal.valueOf(135)).cityId();
    JsonNode first = drafts.find(city).orElseThrow();
    long original = jdbc.sql("""
        INSERT INTO content_item(revision_id, kind, title, body, display_order, illustration_code)
        VALUES (:revision, 'EXPERIENCE', '시장', '시장 골목', 1, 'MARKET') RETURNING id
        """).param("revision", Long.parseLong(first.get("revisionId").asString())).query(Long.class).single();
    drafts.publish(city, 1, drafts.find(city).orElseThrow(), json.readTree("{\"revisionId\":null}"));
    drafts.create(city, 1);
    JsonNode copy = drafts.find(city).orElseThrow();
    assertThat(copy.at("/contentItems/0/illustrationCode").asString()).isEqualTo("MARKET");
    long id = Long.parseLong(copy.at("/contentItems/0/id").asString());
    assertThat(id).isNotEqualTo(original);
    String query = "SELECT illustration_code FROM content_item WHERE id=:id";
    assertThat(jdbc.sql(query).param("id", id).query(String.class).single()).isEqualTo("MARKET");
    JsonNode input = json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":null,"tagline":"여행","tagIds":[],"photos":[],
         "contentItems":[{"id":"%s","kind":"CONSIDERATION","title":"시장","body":"시장 골목",
          "displayOrder":1,"isSelected":true,"sources":[]}],"safetyDraft":null}
        """.formatted(id));
    drafts.replace(city, 1, copy, input);
    assertThat(drafts.find(city).orElseThrow().at("/contentItems/0").has("illustrationCode")).isFalse();
    assertThat(jdbc.sql("SELECT illustration_code IS NULL FROM content_item WHERE id=:id")
        .param("id", id).query(Boolean.class).single()).isTrue();
    assertThat(jdbc.sql(query).param("id", original).query(String.class).single()).isEqualTo("MARKET");
  }

  /**
   * 출처 확인 동작과 제목을 바꿔 이전 근거를 유지할 수 있는지 검사할 안전정보를 구성함.
   *
   * @param sourceId 근거로 연결할 출처 ID
   * @param action 출처 확인 또는 기존 검토 유지 동작
   * @param title 검토 기록과 대조할 안전 공지 제목
   * @return 공식 경보 미발령 항목이 포함된 안전정보 본문
   */
  private ObjectNode safetyInput(String sourceId, String action, String title) {
    return (ObjectNode) json.readTree("""
        {"reviewState":"CHECKED","items":[{"kind":"OFFICIAL_ADVISORY","assessment":"NOT_ISSUED",
         "officialLevel":null,"scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","title":"%s","body":"내용","displayOrder":1,
         "effectiveFrom":null,"effectiveUntil":null,"sources":[{"sourceDocumentId":"%s",
         "evidenceNote":"근거","reviewAction":"%s"}]}]}
        """.formatted(title, sourceId, action));
  }

  /**
   * 확인 시각이 복사되거나 재설정됐는지 비교할 값을 읽음.
   *
   * @param data 안전 항목과 출처가 있는 조회 결과
   * @return 첫 항목의 첫 출처를 확인한 시각 문자열
   */
  private String checkedAt(tools.jackson.databind.JsonNode data) {
    return data.at("/items/0/sources/0/checkedAt").asString();
  }

  /** 초안 저장과 안전정보 재검토마다 편집 버전이 증가하고 작업자와 변경 전후 스냅샷이 한 건씩 남는지 확인함. */
  @Test
  void draftSaveAndSafetyReviewEachRecordExactlyOneBeforeAndAfterSnapshot() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, null, null, null, null, null);
    long city = ids.cityId();
    JsonNode original = drafts.find(city).orElseThrow();
    JsonNode input = json.readTree("""
        {"nameKo":"교토","nameEn":null,"coordinates":null,"tagline":null,
         "tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
    drafts.replace(city, 1, original, input);
    JsonNode saved = drafts.find(city).orElseThrow();
    drafts.reviewSafety(city, 2, saved, json.readTree("""
        {"reviewState":"UNVERIFIED","items":[]}
        """), null);
    JsonNode reviewed = drafts.find(city).orElseThrow();
    assertThat(saved.get("editVersion").asString()).isEqualTo("1");
    assertThat(reviewed.get("editVersion").asString()).isEqualTo("2");

    /**
     * 초안 변경 이력에서 작업자와 같은 리비전의 변경 전후 내용을 한 건으로 비교함.
     *
     * @param actor 초안 변경을 실행한 관리자 ID
     * @param revision 변경한 초안 리비전 ID
     * @param before 수정 직전의 저장 내용
     * @param after 수정 직후의 저장 내용
     */
    record Update(long actor, long revision, JsonNode before, JsonNode after) {}
    List<Update> events = jdbc.sql("""
        SELECT actor_id, revision_ref_id, before_data, after_data
        FROM audit_event WHERE city_ref_id = :city AND action = 'UPDATE_DRAFT' ORDER BY id
        """).param("city", city).query((row, n) -> new Update(
            row.getLong("actor_id"), row.getLong("revision_ref_id"),
            json.readTree(row.getString("before_data")), json.readTree(row.getString("after_data")))).list();
    assertThat(events).containsExactly(
        new Update(1, ids.draftRevisionId(), original, saved),
        new Update(2, ids.draftRevisionId(), saved, reviewed));
  }

  /** 게시본을 복사하면 태그와 출처 확인 기록을 이어받고 폐기한 초안의 리비전 번호는 재사용하지 않는지 확인함. */
  @Test
  void copyingPublishedContentPreservesSourceReviewAndDoesNotReuseDiscardedNumber() {
    AdminCityRepository.CreatedCityIds ids = cities.create(1, 1, "교토", "Kyoto", "여행", BigDecimal.ONE, BigDecimal.ONE);
    long city = ids.cityId();
    String source = sources.create("https://example.org/copy", "출처", null).id();
    JsonNode input = json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":{"latitude":1,"longitude":1},"tagline":"여행",
         "tagIds":["1"],"photos":[],"contentItems":[{"id":null,"kind":"EXPERIENCE","title":"경험",
         "body":"본문","displayOrder":1,"isSelected":true,"sources":[{"sourceDocumentId":"%s",
         "evidenceNote":"근거","reviewAction":"CONFIRM"}]}],"safetyDraft":null}
        """.formatted(source));
    drafts.replace(city, 1, drafts.find(city).orElseThrow(), input);
    JsonNode published = drafts.find(city).orElseThrow();
    RepositoryFixtures.publish(jdbc, city, ids.draftRevisionId());

    drafts.create(city, 2);
    JsonNode first = drafts.find(city).orElseThrow();
    assertThat(first.at("/contentItems/0/id")).isNotEqualTo(published.at("/contentItems/0/id"));
    assertThat(first.at("/contentItems/0/sources")).isEqualTo(published.at("/contentItems/0/sources"));
    assertThat(first.get("tagIds")).isEqualTo(published.get("tagIds"));
    drafts.discard(city, 2, first);
    drafts.create(city, 2);
    JsonNode next = drafts.find(city).orElseThrow();
    assertThat(next.get("revisionNo").asInt()).isGreaterThan(first.get("revisionNo").asInt());
    assertThat(next.at("/contentItems/0/sources")).isEqualTo(published.at("/contentItems/0/sources"));
  }

  /** 존재하지 않는 도시는 조회 결과가 없고 안전정보를 게시하지 않은 도시는 미확인 상태로 조회되는지 확인함. */
  @Test
  void currentSafetyDistinguishesMissingCityAndMissingPublication() {
    assertThat(safety.current(Long.MAX_VALUE)).isEmpty();
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    assertThat(safety.current(city).orElseThrow()).isEqualTo(json.readTree("""
        {"revisionId":null,"reviewState":"UNVERIFIED","publishedAt":null,"publishedBy":null,"items":[]}
        """));
  }

  /** 같은 안전정보를 다시 게시하면 확인자와 시각을 보존하고 제목을 변경하면 두 값을 비우는지 확인함. */
  @Test
  void safetyPublicationPreservesOnlyMatchingReviewedEvidence() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    String source = sources.create("https://example.org/advisory", "공식 출처", null).id();
    long first = drafts.createPublishedSafety(city, 1, null, safetyInput(source, "CONFIRM", "기존"));
    JsonNode firstView = safety.current(city).orElseThrow();
    assertThat(firstView.at("/items/0/sources/0/checkedAt").isNull()).isFalse();
    assertThat(firstView.at("/items/0/sources/0/checkedBy/id").asString()).isEqualTo("1");
    long second = drafts.createPublishedSafety(city, 1, first, safetyInput(source, "KEEP", "기존"));
    JsonNode secondView = safety.current(city).orElseThrow();
    assertThat(checkedAt(secondView)).isEqualTo(checkedAt(firstView));
    assertThat(secondView.at("/items/0/sources/0/checkedBy/id").asString()).isEqualTo("1");
    drafts.createPublishedSafety(city, 1, second, safetyInput(source, "KEEP", "변경"));
    JsonNode changed = safety.current(city).orElseThrow();
    assertThat(changed.at("/items/0/sources/0/checkedAt").isNull()).isTrue();
    assertThat(changed.at("/items/0/sources/0/checkedBy").isNull()).isTrue();
  }

  /** 재저장 시 안전정보 버전과 확인 시각을 유지하고 안전정보만 제거하거나 없는 출처를 연결한 요청은 거부하는지 확인함. */
  @Test
  void savingAndDiscardingSafetyDraftPreservesPreviousRevisionAndRejectsMissingSources() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    String source = sources.create("https://example.org/safety-draft", "안전 출처", null).id();
    ObjectNode input = (ObjectNode) json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,
         "tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
    input.set("safetyDraft", safetyInput(source, "CONFIRM", "처음"));
    drafts.replace(city, 1, drafts.find(city).orElseThrow(), input);
    JsonNode saved = drafts.find(city).orElseThrow();
    String revision = saved.at("/safetyDraft/revisionId").asString();
    assertThat(saved.at("/safetyDraft/items/0/sources/0/checkedAt").isNull()).isFalse();
    input.set("safetyDraft", safetyInput(source, "KEEP", "처음"));
    drafts.replace(city, 1, saved, input);
    JsonNode resaved = drafts.find(city).orElseThrow();
    assertThat(resaved.at("/safetyDraft/revisionId").asString()).isEqualTo(revision);
    assertThat(resaved.at("/safetyDraft/items/0/sources/0/checkedAt"))
        .isEqualTo(saved.at("/safetyDraft/items/0/sources/0/checkedAt"));
    input.putNull("safetyDraft");
    assertThatThrownBy(() -> drafts.replace(city, 1, resaved, input))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("SAFETY_DRAFT_CANNOT_BE_DROPPED"));
    input.set("safetyDraft", safetyInput("9223372036854775807", "CONFIRM", "잘못된 출처"));
    assertThatThrownBy(() -> drafts.replace(city, 1, resaved, input))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
    assertThat(drafts.find(city).orElseThrow()).isEqualTo(resaved);
    drafts.discard(city, 1, drafts.find(city).orElseThrow());
    assertThat(drafts.find(city)).isEmpty();
  }

  /** 경험 삽화 코드를 생략하면 기존 값을 유지하며 삽화를 변경하거나 지워도 출처 확인 시각이 보존되는지 확인함. */
  @Test
  void updatesAndClearsAnIllustrationWithoutChangingSourceConfirmation() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    String source = sources.create("https://example.org/illustration", "검토 출처", null).id();
    JsonNode input = json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,"tagIds":[],"photos":[],
         "contentItems":[{"id":null,"kind":"EXPERIENCE","title":"시장","body":"본문","displayOrder":1,
          "isSelected":true,"illustrationCode":"MARKET",
          "sources":[{"sourceDocumentId":"%s","evidenceNote":"근거","reviewAction":"CONFIRM"}]}],
         "safetyDraft":null}
        """.formatted(source));
    drafts.replace(city, 1, drafts.find(city).orElseThrow(), input);
    JsonNode saved = drafts.find(city).orElseThrow();
    assertThat(saved.at("/contentItems/0/illustrationCode").asString()).isEqualTo("MARKET");
    ObjectNode item = (ObjectNode) input.at("/contentItems/0");
    item.set("id", saved.at("/contentItems/0/id"));
    ((ObjectNode) item.at("/sources/0")).put("reviewAction", "KEEP");
    item.put("illustrationCode", "ALLEY");
    drafts.replace(city, 1, saved, input);
    JsonNode changed = drafts.find(city).orElseThrow();
    assertThat(changed.at("/contentItems/0/illustrationCode").asString()).isEqualTo("ALLEY");
    item.remove("illustrationCode");
    drafts.replace(city, 1, changed, input);
    JsonNode retained = drafts.find(city).orElseThrow();
    assertThat(retained.at("/contentItems/0/illustrationCode").asString()).isEqualTo("ALLEY");
    item.putNull("illustrationCode");
    drafts.replace(city, 1, retained, input);
    JsonNode cleared = drafts.find(city).orElseThrow();
    assertThat(cleared.at("/contentItems/0/illustrationCode").isNull()).isTrue();
    assertThat(cleared.at("/contentItems/0/sources/0/checkedAt"))
        .isEqualTo(saved.at("/contentItems/0/sources/0/checkedAt"));
  }

  /** 콘텐츠 제목이 바뀌면 출처 확인 시각을 지우고 다시 확인해야 기록하는지 확인함. */
  @Test
  void changedContentClearsEvidenceUntilItIsConfirmedAgain() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    String source = sources.create("https://example.org/content-evidence", "검토 출처", null).id();
    ObjectNode input = (ObjectNode) json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,"tagIds":[],"photos":[],
         "contentItems":[{"id":null,"kind":"EXPERIENCE","title":"처음","body":"본문","displayOrder":1,
          "isSelected":true,"sources":[{"sourceDocumentId":"%s","evidenceNote":"근거","reviewAction":"CONFIRM"}]}],
         "safetyDraft":null}
        """.formatted(source));
    drafts.replace(city, 1, drafts.find(city).orElseThrow(), input);
    JsonNode saved = drafts.find(city).orElseThrow();
    assertThat(saved.at("/contentItems/0/sources/0/checkedAt").isNull()).isFalse();
    ObjectNode item = (ObjectNode) input.get("contentItems").get(0);
    item.set("id", saved.at("/contentItems/0/id"));
    item.put("title", "변경");
    ObjectNode evidence = (ObjectNode) item.get("sources").get(0);
    evidence.put("reviewAction", "KEEP");
    drafts.replace(city, 1, saved, input);
    JsonNode changed = drafts.find(city).orElseThrow();
    assertThat(changed.at("/contentItems/0/sources/0/checkedAt").isNull()).isTrue();
    evidence.put("reviewAction", "CONFIRM");
    drafts.replace(city, 1, changed, input);
    assertThat(drafts.find(city).orElseThrow().at("/contentItems/0/sources/0/checkedAt").isNull()).isFalse();
  }

  /** 과거에 동일한 근거가 중복 등록된 경우 하나만 확인됐어도 그 기록을 새 게시본에 승계하지 않는지 확인함. */
  @Test
  void ambiguousLegacyEvidenceNeedsConfirmationEvenIfOnlyOneCopyWasChecked() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    String id = sources.create("https://example.org/legacy", "자료", null).id();
    ObjectNode legacy = safetyInput(id, "CONFIRM", "동일");
    ArrayNode items = (ArrayNode) legacy.get("items");
    items.add(((ObjectNode) safetyInput(id, "KEEP", "동일").at("/items/0")).put("displayOrder", 2));
    long old = drafts.createPublishedSafety(city, 1, null, legacy);
    drafts.createPublishedSafety(city, 1, old, safetyInput(id, "KEEP", "동일"));
    assertThat(safety.current(city).orElseThrow().at("/items/0/sources/0/checkedAt").isNull()).isTrue();
  }
}
