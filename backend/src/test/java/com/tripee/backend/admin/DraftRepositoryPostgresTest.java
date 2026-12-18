package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.*;

@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class DraftRepositoryPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired DraftRepository drafts;
  @Autowired SafetyRepository safety;
  @Autowired SourceRepository sources;
  @Autowired ObjectMapper json;
  @Autowired JdbcClient jdbc;

  @Test
  void copiedExperienceKeepsItsIllustrationUntilItChangesKind() {
    long city = cities.create(1, 1, "교토", "Kyoto", "여행",
        java.math.BigDecimal.valueOf(35), java.math.BigDecimal.valueOf(135))[0];
    var first = drafts.find(city).orElseThrow();
    long original = jdbc.sql("""
        INSERT INTO content_item(revision_id, kind, title, body, display_order, illustration_code)
        VALUES (:revision, 'EXPERIENCE', '시장', '시장 골목', 1, 'MARKET') RETURNING id
        """).param("revision", Long.parseLong(first.get("revisionId").asString())).query(Long.class).single();
    drafts.publish(city, 1, drafts.find(city).orElseThrow(), json.readTree("{\"revisionId\":null}"));
    drafts.create(city, 1);
    var copy = drafts.find(city).orElseThrow();
    assertThat(copy.at("/contentItems/0/illustrationCode").asString()).isEqualTo("MARKET");
    long id = Long.parseLong(copy.at("/contentItems/0/id").asString());
    assertThat(id).isNotEqualTo(original);
    String query = "SELECT illustration_code FROM content_item WHERE id=:id";
    assertThat(jdbc.sql(query).param("id", id).query(String.class).single()).isEqualTo("MARKET");
    var input = json.readTree("""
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

  private ObjectNode safetyInput(String sourceId, String action, String title) {
    return (ObjectNode) json.readTree("""
        {"reviewState":"CHECKED","items":[{"kind":"OFFICIAL_ADVISORY","assessment":"NOT_ISSUED",
         "officialLevel":null,"scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","title":"%s","body":"내용","displayOrder":1,
         "effectiveFrom":null,"effectiveUntil":null,"sources":[{"sourceDocumentId":"%s",
         "evidenceNote":"근거","reviewAction":"%s"}]}]}
        """.formatted(title, sourceId, action));
  }

  private String checkedAt(tools.jackson.databind.JsonNode data) {
    return data.at("/items/0/sources/0/checkedAt").asString();
  }

  @Test
  void safetyPublicationPreservesOnlyMatchingReviewedEvidence() {
    long city = cities.create(1, 1, null, null, null, null, null)[0];
    String source = sources.create("https://example.org/advisory", "공식 출처", null).id();
    long first = drafts.createPublishedSafety(city, 1, null, safetyInput(source, "CONFIRM", "기존"));
    var firstView = safety.current(city).orElseThrow();
    assertThat(firstView.at("/items/0/sources/0/checkedAt").isNull()).isFalse();
    assertThat(firstView.at("/items/0/sources/0/checkedBy/id").asString()).isEqualTo("1");
    long second = drafts.createPublishedSafety(city, 1, first, safetyInput(source, "KEEP", "기존"));
    var secondView = safety.current(city).orElseThrow();
    assertThat(checkedAt(secondView)).isEqualTo(checkedAt(firstView));
    assertThat(secondView.at("/items/0/sources/0/checkedBy/id").asString()).isEqualTo("1");
    drafts.createPublishedSafety(city, 1, second, safetyInput(source, "KEEP", "변경"));
    var changed = safety.current(city).orElseThrow();
    assertThat(changed.at("/items/0/sources/0/checkedAt").isNull()).isTrue();
    assertThat(changed.at("/items/0/sources/0/checkedBy").isNull()).isTrue();
  }

  @Test
  void savingAndDiscardingSafetyDraftPreservesPreviousRevisionAndRejectsMissingSources() {
    long city = cities.create(1, 1, null, null, null, null, null)[0];
    String source = sources.create("https://example.org/safety-draft", "안전 출처", null).id();
    var input = (ObjectNode) json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,
         "tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
    input.set("safetyDraft", safetyInput(source, "CONFIRM", "처음"));
    drafts.replace(city, 1, drafts.find(city).orElseThrow(), input);
    var saved = drafts.find(city).orElseThrow();
    String revision = saved.at("/safetyDraft/revisionId").asString();
    assertThat(saved.at("/safetyDraft/items/0/sources/0/checkedAt").isNull()).isFalse();
    input.set("safetyDraft", safetyInput(source, "KEEP", "처음"));
    drafts.replace(city, 1, saved, input);
    var resaved = drafts.find(city).orElseThrow();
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

  @Test
  void updatesAndClearsAnIllustrationWithoutChangingSourceConfirmation() {
    long city = cities.create(1, 1, null, null, null, null, null)[0];
    String source = sources.create("https://example.org/illustration", "검토 출처", null).id();
    var input = json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,"tagIds":[],"photos":[],
         "contentItems":[{"id":null,"kind":"EXPERIENCE","title":"시장","body":"본문","displayOrder":1,
          "isSelected":true,"illustrationCode":"MARKET",
          "sources":[{"sourceDocumentId":"%s","evidenceNote":"근거","reviewAction":"CONFIRM"}]}],
         "safetyDraft":null}
        """.formatted(source));
    drafts.replace(city, 1, drafts.find(city).orElseThrow(), input);
    var saved = drafts.find(city).orElseThrow();
    assertThat(saved.at("/contentItems/0/illustrationCode").asString()).isEqualTo("MARKET");
    var item = (ObjectNode) input.at("/contentItems/0");
    item.set("id", saved.at("/contentItems/0/id"));
    ((ObjectNode) item.at("/sources/0")).put("reviewAction", "KEEP");
    item.put("illustrationCode", "ALLEY");
    drafts.replace(city, 1, saved, input);
    var changed = drafts.find(city).orElseThrow();
    assertThat(changed.at("/contentItems/0/illustrationCode").asString()).isEqualTo("ALLEY");
    item.remove("illustrationCode");
    drafts.replace(city, 1, changed, input);
    var retained = drafts.find(city).orElseThrow();
    assertThat(retained.at("/contentItems/0/illustrationCode").asString()).isEqualTo("ALLEY");
    item.putNull("illustrationCode");
    drafts.replace(city, 1, retained, input);
    var cleared = drafts.find(city).orElseThrow();
    assertThat(cleared.at("/contentItems/0/illustrationCode").isNull()).isTrue();
    assertThat(cleared.at("/contentItems/0/sources/0/checkedAt"))
        .isEqualTo(saved.at("/contentItems/0/sources/0/checkedAt"));
  }

  @Test
  void changedContentClearsEvidenceUntilItIsConfirmedAgain() {
    long city = cities.create(1, 1, null, null, null, null, null)[0];
    String source = sources.create("https://example.org/content-evidence", "검토 출처", null).id();
    var input = (ObjectNode) json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,"tagIds":[],"photos":[],
         "contentItems":[{"id":null,"kind":"EXPERIENCE","title":"처음","body":"본문","displayOrder":1,
          "isSelected":true,"sources":[{"sourceDocumentId":"%s","evidenceNote":"근거","reviewAction":"CONFIRM"}]}],
         "safetyDraft":null}
        """.formatted(source));
    drafts.replace(city, 1, drafts.find(city).orElseThrow(), input);
    var saved = drafts.find(city).orElseThrow();
    assertThat(saved.at("/contentItems/0/sources/0/checkedAt").isNull()).isFalse();
    var item = (ObjectNode) input.get("contentItems").get(0);
    item.set("id", saved.at("/contentItems/0/id"));
    item.put("title", "변경");
    var evidence = (ObjectNode) item.get("sources").get(0);
    evidence.put("reviewAction", "KEEP");
    drafts.replace(city, 1, saved, input);
    var changed = drafts.find(city).orElseThrow();
    assertThat(changed.at("/contentItems/0/sources/0/checkedAt").isNull()).isTrue();
    evidence.put("reviewAction", "CONFIRM");
    drafts.replace(city, 1, changed, input);
    assertThat(drafts.find(city).orElseThrow().at("/contentItems/0/sources/0/checkedAt").isNull()).isFalse();
  }
}
