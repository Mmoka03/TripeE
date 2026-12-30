package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.model.admin.CityModels;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.repository.city.CityListRepository;
import com.tripee.backend.service.admin.EditLockService;
import com.tripee.backend.service.admin.SafetyService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** PostgreSQL에서 동시 게시와 잘못된 저장 요청이 초안, 공개 안전정보와 감사 이력에 미치는 영향을 검증함. */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest
@org.springframework.context.annotation.Import(ContractCaptureConfiguration.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
class AdminWriteGuardsPostgresTest extends PostgresIntegrationTestBase {
  @Autowired org.springframework.transaction.support.TransactionTemplate transactions;
  @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired AdminCityRepository cities;
  @Autowired AuditRepository audit;
  @Autowired EditLockService locks;
  @Autowired DraftRepository drafts;
  @Autowired SafetyService safety;
  @Autowired CityListRepository publicCities;
  @Autowired SourceRepository sources;

  private final MockHttpSession session = AdminTestSessions.authenticated("1", "admin1");
  private String csrf, path, lease;
  private long city;

  /** 각 테스트에서 교토를 새로 생성하고 관리자 세션의 CSRF 토큰과 해당 도시의 편집 잠금을 확보함. */
  @BeforeEach
  void startEditing() throws Exception {
    csrf = AdminTestSessions.csrfFor(mvc, json, session);

    city = cities.create(1, 1, "교토", "Kyoto", null, BigDecimal.ONE, BigDecimal.ONE).cityId();
    path = "/api/v1/admin/cities/" + city;
    lease = locks.acquire(city, 1, UUID.randomUUID(), session).leaseToken();
  }

  /**
   * 첫 관리자가 편집권을 보유하는 동안 안전정보를 별도로 게시할 두 번째 관리자를 준비함.
   *
   * @return 관리자 ID 2로 인증된 새 세션
   */
  private MockHttpSession secondAdmin() {
    return AdminTestSessions.authenticated("2", "admin2");
  }

  /** 게시본 복사 트랜잭션을 롤백하면 새 초안과 이력이 사라지고 도시와 기존 리비전이 복원되는지 확인함. */
  @Test
  void rollingBackPublishedCopyRestoresCityAndAuditHistory() {
    JsonNode initialDraft = drafts.find(city).orElseThrow();
    long revision = Long.parseLong(initialDraft.get("revisionId").asString());
    transactions.executeWithoutResult(status -> {
      drafts.replace(city, 1, initialDraft, draft().put("tagline", "여행"));
      RepositoryFixtures.publish(jdbc, city, revision);
      jdbc.sql("UPDATE city SET visibility = 'HIDDEN' WHERE id = :city").param("city", city).update();
    });
    CityModels.City publishedCity = cities.find(city);
    List<JsonNode> events = audit.list(city, null, 10);
    transactions.executeWithoutResult(status -> {
      drafts.create(city, 1);
      assertThat(drafts.find(city)).isPresent();
      assertThat(audit.list(city, null, 10)).hasSize(events.size() + 1);
      status.setRollbackOnly();
    });

    assertThat(cities.find(city)).isEqualTo(publishedCity);
    assertThat(drafts.find(city)).isEmpty();
    assertThat(audit.list(city, null, 10)).isEqualTo(events);
    assertThat(jdbc.sql("SELECT count(*) FROM city_revision WHERE city_id = :city")
        .param("city", city).query(Long.class).single()).isEqualTo(1L);
  }

  /** If-Match도 누락된 저장 요청에서 잠금 소유권 오류를 먼저 알리고 초안을 보존하는지 확인함. */
  @Test
  void rejectsWrongLeaseBeforeCheckingMissingIfMatch() throws Exception {
    Optional<JsonNode> before = drafts.find(city);
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", "wrong").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EDIT_LOCK_NOT_OWNED"));
    assertThat(drafts.find(city)).isEqualTo(before);
  }

  /** 두 관리자가 같은 ETag로 동시에 게시하면 안전정보와 감사 이력이 한 건씩만 생기고 다른 요청은 412로 거부되는지 확인함. */
  @Test
  void simultaneousPublicationsWithSameEtagCommitExactlyOneSafetyRevision() throws Exception {
    Optional<JsonNode> before = drafts.find(city);
    String visibility = cities.find(city).visibility();
    MockHttpSession other = secondAdmin();
    String otherCsrf = AdminTestSessions.csrfFor(mvc, json, other);
    String etag = safety.current(city).version();
    ObjectNode first = evidence();
    ObjectNode second = evidence();
    ((ObjectNode) second.at("/items/0")).put("title", "관리자 B");
    var start = new CyclicBarrier(2);
    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      Future<MockHttpServletResponse> a = pool.submit(() -> publishTogether(start, session, csrf, etag, first));
      Future<MockHttpServletResponse> b = pool.submit(() -> publishTogether(start, other, otherCsrf, etag, second));
      List<MockHttpServletResponse> responses = List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
      assertThat(responses).extracting(r -> r.getStatus()).containsExactlyInAnyOrder(200, 412);
      JsonNode currentSafetyData = safety.current(city).value();
      for (MockHttpServletResponse response : responses) {
        JsonNode body = json.readTree(response.getContentAsByteArray());
        if (response.getStatus() == 200) assertThat(body).isEqualTo(currentSafetyData);
        else assertThat(body.get("code").asString()).isEqualTo("SAFETY_VERSION_MISMATCH");
      }
      String id = currentSafetyData.get("revisionId").asString();
      assertThat(cities.find(city).publishedSafetyRevisionId()).isEqualTo(id);
      assertThat(jdbc.sql("SELECT count(*) FROM safety_revision WHERE city_id=:id")
          .param("id", city).query(Long.class).single()).isEqualTo(1L);
      assertThat(audit.list(city, null, 10)).filteredOn(e -> e.get("action").asString().equals("SAFETY_PUBLISH"))
          .singleElement().satisfies(e -> assertThat(e.get("safetyRevisionRefId").asString()).isEqualTo(id));
    }
    assertThat(drafts.find(city)).isEqualTo(before);
    assertThat(cities.find(city).visibility()).isEqualTo(visibility);
    assertThat(locks.heartbeat(city, 1, lease, session)).isNotNull();
  }

  /**
   * 두 작업이 모두 준비될 때까지 기다렸다가 각 세션에서 같은 버전을 조건으로 안전정보를 게시함.
   *
   * @param start 두 게시 요청의 시작 시점을 맞출 동기화 지점
   * @param editor 이번 요청을 실행할 관리자 세션
   * @param token 해당 세션에서 받은 CSRF 토큰
   * @param etag 두 관리자가 공통으로 확인한 안전정보 ETag
   * @param input 각 관리자가 게시할 안전정보 본문
   * @return 성공한 요청과 버전 충돌로 실패한 요청을 구별할 HTTP 응답
   */
  private org.springframework.mock.web.MockHttpServletResponse publishTogether(
      CyclicBarrier start, MockHttpSession editor, String token, String etag, ObjectNode input) throws Exception {
    start.await(5, TimeUnit.SECONDS);
    return mvc.perform(put(path + "/safety").session(editor).header("X-CSRF-TOKEN", token)
        .header("If-Match", etag).contentType(MediaType.APPLICATION_JSON).content(input.toString()))
        .andReturn().getResponse();
  }

  /** 안전정보 변경 후 오래된 버전으로 게시나 재검토를 시도하면 초안을 보존하고 최신 버전으로만 재검토를 허용하는지 확인함. */
  @Test
  void staleSafetyReportsCurrentRevisionAndPreservesDraftUntilReviewed() throws Exception {
    ObjectNode input = evidence();
    Versioned<JsonNode> initialSafety = safety.publish(city, 2, safety.current(city).version(), input, secondAdmin());
    String base = initialSafety.value().get("revisionId").asString();
    writeSafety("/safety", input).andExpect(status().isOk());
    JsonNode before = drafts.find(city).orElseThrow();
    Versioned<JsonNode> publishedSafety = safety.publish(
        city, 2, safety.current(city).version(), input, secondAdmin());
    String latest = publishedSafety.value().get("revisionId").asString();
    List<JsonNode> events = audit.list(city, null, 10);
    ObjectNode expected = json.createObjectNode();
    expected.set("expectedRevisionId", before.get("revisionId"));
    expected.set("expectedEditVersion", before.get("editVersion"));
    postDraft("preview", expected).andExpect(status().isOk()).andExpect(jsonPath("$.canPublish").value(false));
    postDraft("publications", expected).andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("SAFETY_CHANGED"))
        .andExpect(jsonPath("$.context.expectedSafetyRevisionId").value(base))
        .andExpect(jsonPath("$.context.currentSafetyRevisionId").value(latest));
    expected.set("safety", input);
    postDraft("safety-reviews", expected.put("reviewedPublicSafetyRevisionId", "9223372036854775808"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.violations[0].path").value("/reviewedPublicSafetyRevisionId"));
    expected.put("reviewedPublicSafetyRevisionId", base);
    postDraft("safety-reviews", expected).andExpect(status().isConflict())
        .andExpect(jsonPath("$.context.expectedSafetyRevisionId").value(base))
        .andExpect(jsonPath("$.context.currentSafetyRevisionId").value(latest));
    assertThat(drafts.find(city).orElseThrow()).isEqualTo(before);
    assertThat(safety.current(city)).isEqualTo(publishedSafety);
    assertThat(audit.list(city, null, 10)).isEqualTo(events);
    postDraft("safety-reviews", expected.put("reviewedPublicSafetyRevisionId", latest))
        .andExpect(status().isOk()).andExpect(jsonPath("$.baseSafetyRevisionId").value(latest));
  }

  /**
   * 테스트에서 편집 중인 초안의 하위 작업을 세션과 편집권 토큰으로 요청함.
   *
   * @param action 초안 경로 뒤에 붙일 작업 경로
   * @param input 기대 버전 등을 담은 작업별 요청 본문
   * @return 상태 코드와 오류 정보를 검사할 MockMvc 요청 결과
   */
  private ResultActions postDraft(String action, ObjectNode input) throws Exception {
    return mvc.perform(post(path + "/draft/" + action).session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(input.toString()));
  }

  /**
   * DB 세션이 서울 시간과 UTC 중 어느 쪽이든 초안과 게시본의 시각은 마이크로초를 보존해 UTC로 표시하는지 확인함.
   *
   * @param zone PostgreSQL 조회 트랜잭션에 적용할 시간대
   */
  @ParameterizedTest
  @ValueSource(strings = {"UTC", "Asia/Seoul"})
  void timestampsAreUtcRegardlessOfDatabaseSessionZone(String zone) throws Exception {
    ObjectNode input = evidence();
    ((ObjectNode) input.at("/items/0")).put("effectiveFrom", "2026-04-01T09:00:00.123456+09:00");
    writeSafety("/safetyDraft", input).andExpect(status().isOk());
    safety.publish(city, 2, safety.current(city).version(), input, secondAdmin());
    transactions.executeWithoutResult(status -> {
      jdbc.sql("select set_config('TimeZone', :zone, true)").param("zone", zone).query(String.class).single();
      JsonNode draft = drafts.find(city).orElseThrow();
      JsonNode currentSafetyData = safety.current(city).value();
      assertThat(draft.get("updatedAt").asString()).endsWith("Z");
      assertThat(currentSafetyData.get("publishedAt").asString()).endsWith("Z");
      for (JsonNode view : List.of(draft.get("safetyDraft"), currentSafetyData)) {
        JsonNode item = view.at("/items/0");
        assertThat(item.get("effectiveFrom").asString()).isEqualTo("2026-04-01T00:00:00.123456Z");
        assertThat(item.get("effectiveUntil").isNull()).isTrue();
        assertThat(item.at("/sources/0/checkedAt").asString()).endsWith("Z");
        assertThat(item.at("/sources/0/sourceDocument/createdAt").asString()).endsWith("Z");
      }
    });
  }

  /**
   * 기본 좌표 외에는 사진·콘텐츠·안전정보가 없는 저장용 초안을 준비함.
   *
   * @return 검증할 필드를 변경할 수 있는 교토 초안 본문
   */
  private ObjectNode draft() {
    return (ObjectNode) json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":{"latitude":1,"longitude":1},
         "tagline":null,"tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
  }

  /**
   * 실제 출처 문서를 등록하고 해당 출처를 확인 처리하는 도시 전역 안전정보 요청을 구성함.
   *
   * @return 확인할 정부 출처 한 건을 연결한 공식 안전정보 본문
   */
  private ObjectNode evidence() {
    String source = sources.create("https://example.org/safety-" + city, "출처", "공공기관", "GOVERNMENT", "WEBSITE", null).id();
    return (ObjectNode) json.readTree("""
        {"reviewState":"CHECKED","items":[{"kind":"OFFICIAL_ADVISORY","assessment":"NOT_ISSUED",
         "officialLevel":null,"scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","title":"제목","body":"본문","displayOrder":1,
         "effectiveFrom":"2026-04-01T00:00:00Z","effectiveUntil":null,
         "sources":[{"sourceDocumentId":"%s","evidenceNote":"근거","reviewAction":"CONFIRM"}]}]}
        """.formatted(source));
  }

  /**
   * 저장 직전의 초안 버전을 실제 조회 API에서 확인함.
   *
   * @return 다음 조건부 저장에 사용할 초안 ETag
   */
  private String draftEtag() throws Exception {
    return mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andReturn().getResponse().getHeader("ETag");
  }

  /**
   * 최신 ETag와 편집 토큰으로 테스트 초안을 전체 교체함.
   *
   * @param input 저장할 도시 초안의 전체 본문
   * @return 초안 교체의 성공 여부와 오류를 검사할 요청 결과
   */
  private ResultActions save(ObjectNode input) throws Exception {
    return mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", draftEtag())
        .contentType(MediaType.APPLICATION_JSON).content(input.toString()));
  }

  /**
   * 오류 경로의 접두사에 따라 초안 저장, 안전정보 재검토, 독립 게시에 필요한 버전 정보를 붙여 요청함.
   *
   * @param prefix 초안 저장은 {@code /safetyDraft}, 재검토는 {@code /safety}, 독립 게시는 빈 문자열
   * @param value 각 경로에서 같은 규칙으로 검증할 안전정보 본문
   * @return 선택한 저장 경로의 응답 검증에 사용할 요청 결과
   */
  private ResultActions writeSafety(String prefix, ObjectNode value) throws Exception {
    if (prefix.equals("/safetyDraft")) {
      ObjectNode input = draft();
      input.set("safetyDraft", value);
      return save(input);
    }
    Versioned<JsonNode> currentSafety = safety.current(city);
    if (prefix.equals("/safety")) {
      JsonNode before = drafts.find(city).orElseThrow();
      ObjectNode request = json.createObjectNode();
      request.set("expectedRevisionId", before.get("revisionId"));
      request.set("expectedEditVersion", before.get("editVersion"));
      request.set("reviewedPublicSafetyRevisionId", currentSafety.value().get("revisionId"));
      request.set("safety", value);
      return mvc.perform(post(path + "/draft/safety-reviews").session(session).header("X-CSRF-TOKEN", csrf)
          .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(request.toString()));
    }
    return mvc.perform(put(path + "/safety").session(session).header("X-CSRF-TOKEN", csrf)
        .header("If-Match", currentSafety.version()).contentType(MediaType.APPLICATION_JSON).content(value.toString()));
  }

  /**
   * 안전정보 검증에 실패한 필드 경로를 대조하고 초안, 게시된 안전정보와 감사 이력이 그대로인지 확인함.
   *
   * @param prefix 본문에서 안전정보가 위치한 경로로, 독립 게시에서는 빈 문자열
   * @param input 검증에 실패해야 하는 안전정보 본문
   * @param field 안전정보 안에서 위반한 항목의 상대 경로
   */
  private void assertRejectedSafety(String prefix, ObjectNode input, String field) throws Exception {
    Optional<JsonNode> before = drafts.find(city);
    Versioned<JsonNode> publishedSafety = safety.current(city);
    List<JsonNode> events = audit.list(city, null, 10);
    writeSafety(prefix, input).andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.violations[0].path").value(prefix + field));
    assertThat(drafts.find(city)).isEqualTo(before);
    assertThat(safety.current(city)).isEqualTo(publishedSafety);
    assertThat(audit.list(city, null, 10)).isEqualTo(events);
  }

  /**
   * 표시 순서와 시간대 표기만 다른 안전정보 항목의 중복 근거를 세 가지 저장 경로에서 모두 거부하는지 확인함.
   *
   * @param prefix 저장 경로에 따라 달라지는 안전정보의 JSON Pointer 접두사
   */
  @ParameterizedTest
  @ValueSource(strings = {"/safetyDraft", "/safety", ""})
  void rejectsRepeatedEvidenceEvenWhenOrderAndTimeOffsetDiffer(String prefix) throws Exception {
    ObjectNode input = evidence();
    writeSafety(prefix, input).andExpect(status().isOk());
    ArrayNode items = (ArrayNode) input.get("items");
    ObjectNode first = (ObjectNode) items.get(0);
    ((ObjectNode) first.at("/sources/0")).put("reviewAction", "KEEP");
    // 첫 항목의 UTC 자정과 같은 시각을 한국 시간으로 표기해 중복 판정이 시각 표현에 좌우되는지 검증함.
    items.add(first.deepCopy().put("displayOrder", 2).put("effectiveFrom", "2026-04-01T09:00:00+09:00"));
    assertRejectedSafety(prefix, input, "/items/1/sources/0/sourceDocumentId");
    assertRejectedSafety(prefix, input, "/items/1/sources/0/sourceDocumentId");
  }

  /** 출처를 공유하는 항목의 순서를 바꿔도 확인 기록이 유지되고 근거를 수정한 항목만 확인이 해제되는지 확인함. */
  @Test
  void reorderedItemsShareASourceButKeepIndependentChecks() throws Exception {
    ObjectNode input = evidence();
    ArrayNode items = (ArrayNode) input.get("items");
    ObjectNode first = (ObjectNode) items.get(0);
    ObjectNode second = first.deepCopy().put("displayOrder", 2).put("title", "두 번째");
    items.add(second);
    writeSafety("/safetyDraft", input).andExpect(status().isOk());
    JsonNode original = drafts.find(city).orElseThrow().at("/safetyDraft/items");
    first.put("displayOrder", 2);
    second.put("displayOrder", 1);
    for (JsonNode item : items) ((ObjectNode) item.at("/sources/0")).put("reviewAction", "KEEP");
    for (int i = 0; i < 2; i++) {
      writeSafety("/safetyDraft", input).andExpect(status().isOk());
      JsonNode saved = drafts.find(city).orElseThrow().at("/safetyDraft/items");
      assertThat(saved.at("/0/sources")).isEqualTo(original.at("/1/sources"));
      assertThat(saved.at("/1/sources")).isEqualTo(original.at("/0/sources"));
    }
    ((ObjectNode) first.at("/sources/0")).put("evidenceNote", "수정한 근거");
    writeSafety("/safetyDraft", input).andExpect(status().isOk());
    JsonNode updated = drafts.find(city).orElseThrow().at("/safetyDraft/items");
    assertThat(updated.at("/1/sources/0/checkedAt").isNull()).isTrue();
    assertThat(updated.at("/0/sources")).isEqualTo(original.at("/1/sources"));
  }

  /**
   * 준비 중인 도시의 이름이나 좌표를 지우면 저장을 차단하고 공개 목록과 초안 버전, 이력을 유지하는지 확인함.
   *
   * @param field 준비 중 도시의 표시 조건을 깨기 위해 null로 바꿀 필드명
   */
  @ParameterizedTest
  @ValueSource(strings = {"nameKo", "nameEn", "coordinates"})
  void preparingCityCannotDisappearFromPublicList(String field) throws Exception {
    cities.changeVisibility(city, 1, "PREPARING", cities.find(city));
    Optional<JsonNode> before = drafts.find(city);
    String tag = draftEtag();
    List<JsonNode> events = audit.list(city, null, 10);
    assertThat(publicCities.list(null)).anyMatch(c -> c.id().equals(Long.toString(city)));
    save(draft().putNull(field)).andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PREPARING_REQUIRES_REVISION"));
    assertThat(publicCities.list(null)).anyMatch(c -> c.id().equals(Long.toString(city)));
    assertThat(drafts.find(city)).isEqualTo(before);
    assertThat(draftEtag()).isEqualTo(tag);
    assertThat(audit.list(city, null, 10)).isEqualTo(events);
  }

  /** 비공개 도시에서는 좌표가 없는 미완성 초안도 저장할 수 있는지 확인함. */
  @Test
  void hiddenCityMayStillHaveIncompleteDraft() throws Exception {
    save(draft().putNull("coordinates")).andExpect(status().isOk());
  }

  /**
   * 안전정보 종료 시각이 시작보다 늦고 소수점 이하가 여섯 자리 이내여야 저장되는지 확인함.
   *
   * @param prefix 초안 저장, 재검토 또는 독립 게시의 오류 경로 접두사
   */
  @ParameterizedTest
  @ValueSource(strings = {"/safetyDraft", "/safety", ""})
  void validatesTimePrecisionAndRangeBeforeWritingSafety(String prefix) throws Exception {
    ObjectNode input = evidence();
    ObjectNode item = (ObjectNode) input.at("/items/0");
    item.put("effectiveUntil", "2026-04-01T09:00:00+09:00");
    assertRejectedSafety(prefix, input, "/items/0/effectiveUntil");
    item.put("effectiveUntil", "2026-03-31T23:59:59Z");
    assertRejectedSafety(prefix, input, "/items/0/effectiveUntil");
    item.put("effectiveFrom", "2026-04-01T00:00:00.0000001Z");
    item.put("effectiveUntil", "2026-04-01T00:00:00.0000002Z");
    assertRejectedSafety(prefix, input, "/items/0/effectiveFrom");
    item.put("effectiveFrom", "2026-04-01T00:00:00.000000Z");
    item.put("effectiveUntil", "2026-04-01T09:00:00.0000010+09:00");
    assertRejectedSafety(prefix, input, "/items/0/effectiveUntil");
    item.put("effectiveUntil", "2026-04-01T09:00:00.000001+09:00");
    writeSafety(prefix, input).andExpect(status().isOk());
  }

  /** 여러 출처 중 누락된 문서의 배열 위치를 안전정보와 일반 콘텐츠별로 알리고 기존 초안을 유지하는지 확인함. */
  @Test
  void batchSourceLookupReportsTheMissingLinkIndexAndKeepsExistingChecks() throws Exception {
    ObjectNode value = evidence();
    ArrayNode links = (ArrayNode) value.at("/items/0/sources");
    links.add(((ObjectNode) links.get(0)).deepCopy().put("sourceDocumentId", "9223372036854775807"));
    assertRejectedSafety("/safetyDraft", value, "/items/0/sources/1/sourceDocumentId");
    ObjectNode input = draft();
    ObjectNode content = input.putArray("contentItems").addObject().putNull("id").put("kind", "EXPERIENCE")
        .put("title", "항목").put("body", "내용").put("displayOrder", 1).put("isSelected", true);
    content.set("sources", links);
    Optional<JsonNode> before = drafts.find(city);
    save(input).andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.violations[0].path").value("/contentItems/0/sources/1/sourceDocumentId"));
    assertThat(drafts.find(city)).isEqualTo(before);
  }
}
