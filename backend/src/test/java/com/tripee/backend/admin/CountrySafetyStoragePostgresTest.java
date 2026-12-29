package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetyRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("postgres")
@Tag("repository")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class CountrySafetyStoragePostgresTest extends PostgresIntegrationTestBase {
  @Autowired SafetyRepository safety;
  @Autowired DraftRepository drafts;
  @Autowired SourceRepository sources;
  @Autowired ObjectMapper json;

  @Test
  void keepsTheOriginalEvidenceAndActorWhenASecondAdminFlagsTheNationalBulletinForRechecking() {
    Long id = safety.lockCountry("JP").orElseThrow();
    SourceRepository.Source source = sources.create(
        "https://example.org/notice", "공식 공지", "공공기관", "GOVERNMENT", "SNS", null);
    long first = drafts.createPublishedCountrySafety(id, 1, null, bulletin(source.id(), "ACTIVE", "CONFIRM"));
    long second = drafts.createPublishedCountrySafety(id, 2, first, bulletin(source.id(), "RECHECKING", "KEEP"));
    JsonNode old = safety.countryRevision("JP", first).orElseThrow();
    JsonNode latest = safety.currentForCountry("JP").orElseThrow();
    String proof = "/items/0/sources/0";
    assertThat(latest.get("revisionId").asString()).isEqualTo(Long.toString(second));
    assertThat(latest.get("baseRevisionId").asString()).isEqualTo(Long.toString(first));
    assertThat(old.get("baseRevisionId").isNull()).isTrue();
    assertThat(old.at("/items/0/reliabilityStatus").asString()).isEqualTo("ACTIVE");
    assertThat(latest.at("/items/0/reliabilityStatus").asString()).isEqualTo("RECHECKING");
    assertThat(latest.at(proof + "/sourceDocument/publisherType").asString()).isEqualTo("GOVERNMENT");
    assertThat(latest.at(proof + "/sourceDocument/channel").asString()).isEqualTo("SNS");
    assertThat(latest.at(proof + "/evidenceExcerpt").asString()).isEqualTo("원문 발췌");
    assertThat(latest.at(proof + "/checkedBy/id").asString()).isEqualTo("1");
    assertThat(latest.at(proof + "/checkedAt")).isEqualTo(old.at(proof + "/checkedAt"));
    assertThat(safety.countryRevision("KR", first)).isEmpty();
  }

  private JsonNode bulletin(String sourceId, String status, String action) {
    return json.readTree("""
        {"reviewState":"CHECKED","items":[{
          "kind":"OFFICIAL_ADVISORY","assessment":"ISSUED","officialLevel":"LEVEL_1","scopeType":"COUNTRY_WIDE",
          "originalScopeText":"일본 전역","cityCoverage":"WHOLE_CITY","cityScopeNote":"전역",
          "title":"안전 공지","body":"검증 자료","displayOrder":1,"reliabilityStatus":"%s",
          "sources":[{"sourceDocumentId":"%s","evidenceNote":"확인","evidenceExcerpt":"원문 발췌","reviewAction":"%s"}]}]}
        """.formatted(status, sourceId, action));
  }
}
