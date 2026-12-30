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

/** PostgreSQL에서 국가 안전정보의 버전 연결과 출처 확인 기록의 보존을 검증함. */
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

  /** 다른 관리자가 국가 공지를 재확인 중으로 바꿔도 이전 버전과 원문 발췌, 최초 확인자와 확인 시각이 유지되는지 확인함. */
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

  /**
   * 일본 전국 공지의 검토 상태를 바꾸면서 동일한 출처 기록의 유지 여부를 검사할 요청을 구성함.
   *
   * @param sourceId 원문 발췌와 연결할 출처 문서 ID
   * @param status 공식 여행경보의 자료 신뢰 상태
   * @param action 출처를 새로 확인하거나 기존 기록을 유지할 검토 동작
   * @return 일본 전역에 적용되는 1단계 공식 여행경보 본문
   */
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
