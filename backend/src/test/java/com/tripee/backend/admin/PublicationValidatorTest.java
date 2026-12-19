package com.tripee.backend.admin;

import com.tripee.backend.common.exception.Violation;
import com.tripee.backend.service.admin.PublicationValidator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("service")
class PublicationValidatorTest {
  private final JsonMapper json = new JsonMapper();
  private final PublicationValidator validator = new PublicationValidator();

  @Test
  void oneVerifiedSourceIsSufficientForBothContentAndSafety() {
    var draft = json.readTree("""
        {"nameKo":"도시","nameEn":"City","coordinates":{},"tagline":"소개","photos":[],
         "contentItems":[{"kind":"EXPERIENCE","isSelected":true,"title":"제목","body":"본문",
         "sources":[{"checkedAt":null,"evidenceNote":null},{"checkedAt":"2026-01-01T00:00:00Z","evidenceNote":"근거"}]}]}
        """);
    var safety = json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","title":"제목","body":"본문",
         "scopeType":"CITY","originalScopeText":"도시","cityCoverage":"WHOLE_CITY","cityScopeNote":"전역",
         "sources":[{"checkedAt":null,"evidenceNote":null},{"checkedAt":"2026-01-01T00:00:00Z","evidenceNote":"근거"}]}]}
        """);
    assertThat(validator.validate(draft, safety)).extracting(Violation::code).doesNotContain("SOURCE_UNCHECKED");
  }

  @Test
  void unverifiedSafetyCanBeEmptyButNotContainUnreviewedItems() {
    var empty = json.readTree("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
    assertThat(validator.validateSafety(empty)).isEmpty();
    var incomplete = json.readTree("""
        {"reviewState":"UNVERIFIED","items":[{"kind":"LOCAL_CAUTION","title":null,"body":null,
         "scopeType":null,"originalScopeText":null,"cityCoverage":null,"cityScopeNote":null,"sources":[]}]}
        """);
    assertThat(validator.validateSafety(incomplete)).extracting(Violation::code)
        .contains("SAFETY_UNVERIFIED", "REQUIRED", "SOURCE_UNCHECKED");
  }

  @Test
  void checkedSafetyRequiresOfficialAdvisoryAndVerifiedSource() {
    var localOnly = json.readTree("""
        {"reviewState":"CHECKED","items":[{"kind":"LOCAL_CAUTION","title":"제목","body":"본문",
         "scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","sources":[{"sourceDocument":{"publisherType":"OPERATOR"},
         "checkedAt":"2026-01-01T00:00:00Z","evidenceNote":"확인"}]}]}
        """);
    assertThat(validator.validateSafety(localOnly)).extracting(Violation::code)
        .containsExactly("OFFICIAL_REQUIRED");
  }

  @Test
  void requiresCoreFieldsPhotosAndAllSelectedContentCategories() {
    var draft = json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,"photos":[],"contentItems":[]}
        """);
    var safety = json.readTree("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
    assertThat(validator.validate(draft, safety)).extracting(Violation::code)
        .contains("REQUIRED", "REQUIRED_EXPERIENCE", "REQUIRED_VISIT_PERIOD",
            "REQUIRED_ARRIVAL", "REQUIRED_LOCAL_TRANSPORT");
    assertThat(validator.validate(draft, safety)).extracting(Violation::path)
        .contains("/nameKo", "/nameEn", "/coordinates", "/tagline", "/photos");
  }

  @Test
  void selectedContentAndPhotosNeedConfirmedRightsAndEvidence() {
    var draft = json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":{},"tagline":"여행",
         "photos":[{"altText":null,"asset":{"rightsCheckedAt":null}}],
         "contentItems":[{"kind":"EXPERIENCE","isSelected":true,"title":null,"body":null,"sources":[]}]}
        """);
    var safety = json.readTree("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
    assertThat(validator.validate(draft, safety)).extracting(Violation::code)
        .contains("RIGHTS_UNCHECKED", "SOURCE_UNCHECKED", "REQUIRED");
  }

  @Test
  void partialSafetyNeedsAtLeastOneItemAndCheckedSafetyNeedsVerifiedOfficialItem() {
    var partial = json.readTree("{\"reviewState\":\"PARTIAL\",\"items\":[]}");
    assertThat(validator.validateSafety(partial)).extracting(Violation::code).contains("REQUIRED");
    var official = json.readTree("""
        {"reviewState":"CHECKED","items":[{"kind":"OFFICIAL_ADVISORY","title":"제목","body":"본문",
         "scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","sources":[{"sourceDocument":{"publisherType":"GOVERNMENT","channel":"SNS"},
         "checkedAt":"2026-01-01T00:00:00Z","evidenceNote":"확인"}]}]}
        """);
    assertThat(validator.validateSafety(official)).isEmpty();
    var source = (tools.jackson.databind.node.ObjectNode) official.get("items").get(0).get("sources").get(0);
    source.putNull("evidenceNote");
    assertThat(validator.validateSafety(official)).extracting(Violation::code).contains("SOURCE_UNCHECKED");
    source.put("evidenceNote", "확인").putNull("checkedAt");
    assertThat(validator.validateSafety(official)).extracting(Violation::code).contains("SOURCE_UNCHECKED");
  }

  private tools.jackson.databind.node.ObjectNode localNotice() {
    return (tools.jackson.databind.node.ObjectNode) json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","title":"입구 통제","body":"동쪽 입구",
         "scopeType":"SPECIFIC_PLACE","originalScopeText":"동쪽 입구","cityCoverage":"PART_OF_CITY",
         "cityScopeNote":"교토역","sources":[{"sourceDocument":{"publisherType":"OPERATOR","url":"https://example.org/a"},
         "checkedAt":"2026-01-01T09:00:00Z","evidenceNote":"담당자 대조"}]}]}
        """);
  }

  @Test
  void mediaAndUnknownRequireDeliberateExceptionAndCannotIssueOfficialAdvisories() {
    var notice = localNotice();
    var item = (tools.jackson.databind.node.ObjectNode) notice.at("/items/0");
    var doc = (tools.jackson.databind.node.ObjectNode) item.at("/sources/0/sourceDocument");
    for (String type : java.util.List.of("MEDIA", "INDIVIDUAL", "UNKNOWN")) {
      doc.put("publisherType", type);
      assertThat(validator.validateSafety(notice)).extracting(Violation::code)
          .containsExactly("EXCEPTION_REASON_REQUIRED");
    }
    item.put("exceptionReason", "관리자가 원문 확인 후 예외 승인");
    assertThat(validator.validateSafety(notice)).isEmpty();
    item.put("kind", "OFFICIAL_ADVISORY");
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("OFFICIAL_SOURCE_REQUIRED");
  }

  @Test
  void newPublicationRulesDoNotBlockGeneralEditsWithPreviouslyPublishedUnclassifiedSafety() {
    var legacy = localNotice().put("revisionId", "2");
    ((tools.jackson.databind.node.ObjectNode) legacy.at("/items/0/sources/0/sourceDocument")).put("publisherType", "UNKNOWN");
    var draft = (tools.jackson.databind.node.ObjectNode) json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,"photos":[],"contentItems":[],"safetyDraft":null}
        """);
    assertThat(validator.validate(draft, legacy)).extracting(Violation::code)
        .doesNotContain("EXCEPTION_REASON_REQUIRED");
    draft.set("safetyDraft", legacy);
    assertThat(validator.validate(draft, legacy)).extracting(Violation::code)
        .contains("EXCEPTION_REASON_REQUIRED");
  }

  @Test
  void recheckingOnlyPreservesTheActualPublishedClaimAndAllItsEvidence() {
    var prior = localNotice();
    ((tools.jackson.databind.node.ObjectNode) prior.at("/items/0/sources/0/sourceDocument")).put("publisherType", "UNKNOWN");
    var candidate = prior.deepCopy();
    var item = (tools.jackson.databind.node.ObjectNode) candidate.at("/items/0");
    item.put("reliabilityStatus", "RECHECKING");
    assertThat(validator.validateSafety(candidate, prior)).isEmpty();
    assertThat(validator.validateSafety(candidate)).extracting(Violation::code)
        .containsExactly("RECHECK_PREVIOUS_REQUIRED");
    ((tools.jackson.databind.node.ObjectNode) candidate.at("/items/0/sources/0")).put("evidenceExcerpt", "새 근거");
    assertThat(validator.validateSafety(candidate, prior)).extracting(Violation::code)
        .containsExactly("RECHECK_PREVIOUS_REQUIRED");
    ((tools.jackson.databind.node.ObjectNode) candidate.at("/items/0/sources/0")).remove("evidenceExcerpt");
    ((tools.jackson.databind.node.ObjectNode) prior.at("/items/0")).put("reliabilityStatus", "ENDED");
    assertThat(validator.validateSafety(candidate, prior)).extracting(Violation::code)
        .containsExactly("RECHECK_PREVIOUS_REQUIRED");
  }

  @Test
  void conflictingMaterialRequiresTwoDistinctCheckedDocumentsAndPublicSummary() {
    var notice = localNotice();
    var item = (tools.jackson.databind.node.ObjectNode) notice.at("/items/0");
    item.put("reliabilityStatus", "CONFLICT");
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactlyInAnyOrder("CONFLICT_SOURCES_REQUIRED", "CONFLICT_SUMMARY_REQUIRED");
    item.put("conflictSummary", "두 운영기관의 통제 종료 시각이 다름");
    var sources = (tools.jackson.databind.node.ArrayNode) item.get("sources");
    var second = (tools.jackson.databind.node.ObjectNode) sources.get(0).deepCopy();
    sources.add(second);
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("CONFLICT_SOURCES_REQUIRED");
    ((tools.jackson.databind.node.ObjectNode) second.get("sourceDocument")).put("url", "https://example.net/b");
    assertThat(validator.validateSafety(notice)).isEmpty();
  }

  @Test
  void explicitlyEndingAnItemRequiresAReviewAtOrAfterThePublishedDeadline() {
    var notice = localNotice();
    var item = (tools.jackson.databind.node.ObjectNode) notice.at("/items/0");
    item.put("reliabilityStatus", "ENDED");
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("END_REVIEW_REQUIRED");
    item.put("effectiveUntil", "2026-01-01T18:30:00+09:00");
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("END_REVIEW_REQUIRED");
    ((tools.jackson.databind.node.ObjectNode) item.at("/sources/0")).put("checkedAt", "2026-01-01T21:00:00+09:00");
    assertThat(validator.validateSafety(notice)).isEmpty();
    item.put("kind", "OFFICIAL_ADVISORY").put("exceptionReason", "운영기관 게시물도 검토함");
    var govSource = (tools.jackson.databind.node.ObjectNode) item.at("/sources/0").deepCopy();
    ((tools.jackson.databind.node.ObjectNode) govSource.get("sourceDocument")).put("publisherType", "GOVERNMENT");
    govSource.put("checkedAt", "2026-01-01T17:00:00+09:00");
    ((tools.jackson.databind.node.ArrayNode) item.get("sources")).add(govSource);
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("END_REVIEW_REQUIRED");
    govSource.put("checkedAt", "2026-01-01T21:00:00+09:00");
    assertThat(validator.validateSafety(notice)).isEmpty();
  }
}
