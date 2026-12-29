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

  @BeforeEach
  void startEditing() throws Exception {
    csrf = AdminTestSessions.csrfFor(mvc, json, session);

    city = cities.create(1, 1, "교토", "Kyoto", null, BigDecimal.ONE, BigDecimal.ONE).cityId();
    path = "/api/v1/admin/cities/" + city;
    lease = locks.acquire(city, 1, UUID.randomUUID(), session).leaseToken();
  }

  private MockHttpSession secondAdmin() {
    return AdminTestSessions.authenticated("2", "admin2");
  }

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

  @Test
  void rejectsWrongLeaseBeforeCheckingMissingIfMatch() throws Exception {
    Optional<JsonNode> before = drafts.find(city);
    mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", "wrong").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EDIT_LOCK_NOT_OWNED"));
    assertThat(drafts.find(city)).isEqualTo(before);
  }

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

  private org.springframework.mock.web.MockHttpServletResponse publishTogether(
      CyclicBarrier start, MockHttpSession editor, String token, String etag, ObjectNode input) throws Exception {
    start.await(5, TimeUnit.SECONDS);
    return mvc.perform(put(path + "/safety").session(editor).header("X-CSRF-TOKEN", token)
        .header("If-Match", etag).contentType(MediaType.APPLICATION_JSON).content(input.toString()))
        .andReturn().getResponse();
  }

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

  private ResultActions postDraft(String action, ObjectNode input) throws Exception {
    return mvc.perform(post(path + "/draft/" + action).session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).contentType(MediaType.APPLICATION_JSON).content(input.toString()));
  }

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

  private ObjectNode draft() {
    return (ObjectNode) json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":{"latitude":1,"longitude":1},
         "tagline":null,"tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
  }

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

  private String draftEtag() throws Exception {
    return mvc.perform(get(path + "/draft").session(session).header("X-Edit-Lock-Token", lease))
        .andExpect(status().isOk()).andReturn().getResponse().getHeader("ETag");
  }

  private ResultActions save(ObjectNode input) throws Exception {
    return mvc.perform(put(path + "/draft").session(session).header("X-CSRF-TOKEN", csrf)
        .header("X-Edit-Lock-Token", lease).header("If-Match", draftEtag())
        .contentType(MediaType.APPLICATION_JSON).content(input.toString()));
  }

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

  @ParameterizedTest
  @ValueSource(strings = {"/safetyDraft", "/safety", ""})
  void rejectsRepeatedEvidenceEvenWhenOrderAndTimeOffsetDiffer(String prefix) throws Exception {
    ObjectNode input = evidence();
    writeSafety(prefix, input).andExpect(status().isOk());
    ArrayNode items = (ArrayNode) input.get("items");
    ObjectNode first = (ObjectNode) items.get(0);
    ((ObjectNode) first.at("/sources/0")).put("reviewAction", "KEEP");
    items.add(first.deepCopy().put("displayOrder", 2).put("effectiveFrom", "2026-04-01T09:00:00+09:00"));
    assertRejectedSafety(prefix, input, "/items/1/sources/0/sourceDocumentId");
    assertRejectedSafety(prefix, input, "/items/1/sources/0/sourceDocumentId");
  }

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

  @Test
  void hiddenCityMayStillHaveIncompleteDraft() throws Exception {
    save(draft().putNull("coordinates")).andExpect(status().isOk());
  }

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
