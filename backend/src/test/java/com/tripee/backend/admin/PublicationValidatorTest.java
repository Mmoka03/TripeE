package com.tripee.backend.admin;

import com.tripee.backend.common.exception.Violation;
import com.tripee.backend.service.admin.PublicationValidator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

/** 도시 게시에 필요한 기본 정보와 사진 권리, 콘텐츠 출처, 안전정보의 검토 상태를 함께 검증함. */
@Tag("service")
class PublicationValidatorTest {
  private final JsonMapper json = new JsonMapper();
  private final PublicationValidator validator = new PublicationValidator();

  /** 미확인 출처가 섞여 있어도 일반 콘텐츠와 안전정보에 각각 확인한 근거가 하나씩 있으면 출처 오류가 없는지 확인함. */
  @Test
  void oneVerifiedSourceIsSufficientForBothContentAndSafety() {
    JsonNode draft = json.readTree("""
        {"nameKo":"도시","nameEn":"City","coordinates":{},"tagline":"소개","photos":[],
         "contentItems":[{"kind":"EXPERIENCE","isSelected":true,"title":"제목","body":"본문",
         "sources":[{"checkedAt":null,"evidenceNote":null},{"checkedAt":"2026-01-01T00:00:00Z","evidenceNote":"근거"}]}]}
        """);
    JsonNode safety = json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","title":"제목","body":"본문",
         "scopeType":"CITY","originalScopeText":"도시","cityCoverage":"WHOLE_CITY","cityScopeNote":"전역",
         "sources":[{"checkedAt":null,"evidenceNote":null},{"checkedAt":"2026-01-01T00:00:00Z","evidenceNote":"근거"}]}]}
        """);
    assertThat(validator.validate(draft, safety)).extracting(Violation::code).doesNotContain("SOURCE_UNCHECKED");
  }

  /** 미검증 안전정보는 빈 목록을 허용하되 미완성 항목을 넣으면 검토 상태, 필수값과 출처 오류를 함께 보고하는지 확인함. */
  @Test
  void unverifiedSafetyCanBeEmptyButNotContainUnreviewedItems() {
    JsonNode empty = json.readTree("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
    assertThat(validator.validateSafety(empty)).isEmpty();
    JsonNode incomplete = json.readTree("""
        {"reviewState":"UNVERIFIED","items":[{"kind":"LOCAL_CAUTION","title":null,"body":null,
         "scopeType":null,"originalScopeText":null,"cityCoverage":null,"cityScopeNote":null,"sources":[]}]}
        """);
    assertThat(validator.validateSafety(incomplete)).extracting(Violation::code)
        .contains("SAFETY_UNVERIFIED", "REQUIRED", "SOURCE_UNCHECKED");
  }

  /** 확인한 지역 주의사항이 있어도 공식 권고가 없으면 검토 완료로 게시할 수 없는지 확인함. */
  @Test
  void checkedSafetyRequiresOfficialAdvisoryAndVerifiedSource() {
    JsonNode localOnly = json.readTree("""
        {"reviewState":"CHECKED","items":[{"kind":"LOCAL_CAUTION","title":"제목","body":"본문",
         "scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","sources":[{"sourceDocument":{"publisherType":"OPERATOR"},
         "checkedAt":"2026-01-01T00:00:00Z","evidenceNote":"확인"}]}]}
        """);
    assertThat(validator.validateSafety(localOnly)).extracting(Violation::code)
        .containsExactly("OFFICIAL_REQUIRED");
  }

  /** 빈 초안에서 도시 이름, 좌표, 소개, 사진과 필수 콘텐츠 네 종류의 누락을 모두 찾아내는지 확인함. */
  @Test
  void requiresCoreFieldsPhotosAndAllSelectedContentCategories() {
    JsonNode draft = json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,"photos":[],"contentItems":[]}
        """);
    JsonNode safety = json.readTree("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
    assertThat(validator.validate(draft, safety)).extracting(Violation::code)
        .contains("REQUIRED", "REQUIRED_EXPERIENCE", "REQUIRED_VISIT_PERIOD",
            "REQUIRED_ARRIVAL", "REQUIRED_LOCAL_TRANSPORT");
    assertThat(validator.validate(draft, safety)).extracting(Violation::path)
        .contains("/nameKo", "/nameEn", "/coordinates", "/tagline", "/photos");
  }

  /** 사진의 권리 확인과 선택한 콘텐츠의 근거가 모두 빠졌을 때 두 오류를 필수값 누락과 함께 반환하는지 확인함. */
  @Test
  void selectedContentAndPhotosNeedConfirmedRightsAndEvidence() {
    JsonNode draft = json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":{},"tagline":"여행",
         "photos":[{"altText":null,"asset":{"rightsCheckedAt":null}}],
         "contentItems":[{"kind":"EXPERIENCE","isSelected":true,"title":null,"body":null,"sources":[]}]}
        """);
    JsonNode safety = json.readTree("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
    assertThat(validator.validate(draft, safety)).extracting(Violation::code)
        .contains("RIGHTS_UNCHECKED", "SOURCE_UNCHECKED", "REQUIRED");
  }

  /** 부분 검토에는 항목이 필요하고 검토 완료의 공식 권고에는 근거와 확인 시각이 모두 필요한지 검증함. */
  @Test
  void partialSafetyNeedsAtLeastOneItemAndCheckedSafetyNeedsVerifiedOfficialItem() {
    JsonNode partial = json.readTree("{\"reviewState\":\"PARTIAL\",\"items\":[]}");
    assertThat(validator.validateSafety(partial)).extracting(Violation::code).contains("REQUIRED");
    JsonNode official = json.readTree("""
        {"reviewState":"CHECKED","items":[{"kind":"OFFICIAL_ADVISORY","title":"제목","body":"본문",
         "scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","sources":[{"sourceDocument":{"publisherType":"GOVERNMENT","channel":"SNS"},
         "checkedAt":"2026-01-01T00:00:00Z","evidenceNote":"확인"}]}]}
        """);
    assertThat(validator.validateSafety(official)).isEmpty();
    ObjectNode source = (ObjectNode) official.get("items").get(0).get("sources").get(0);
    source.putNull("evidenceNote");
    assertThat(validator.validateSafety(official)).extracting(Violation::code).contains("SOURCE_UNCHECKED");
    source.put("evidenceNote", "확인").putNull("checkedAt");
    assertThat(validator.validateSafety(official)).extracting(Violation::code).contains("SOURCE_UNCHECKED");
  }

  /**
   * 출처 유형과 신뢰 상태를 바꿔 비교할 수 있도록 운영기관 공지를 확인한 지역 주의사항을 구성함.
   *
   * @return 출처와 신뢰 상태를 변경하면서 게시 요건을 검사할 현지 주의사항 본문
   */
  private tools.jackson.databind.node.ObjectNode localNotice() {
    return (tools.jackson.databind.node.ObjectNode) json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","title":"입구 통제","body":"동쪽 입구",
         "scopeType":"SPECIFIC_PLACE","originalScopeText":"동쪽 입구","cityCoverage":"PART_OF_CITY",
         "cityScopeNote":"교토역","sources":[{"sourceDocument":{"publisherType":"OPERATOR","url":"https://example.org/a"},
         "checkedAt":"2026-01-01T09:00:00Z","evidenceNote":"담당자 대조"}]}]}
        """);
  }

  /** 언론·개인·미분류 출처에 예외 사유가 필요하며 미분류 출처는 예외 사유가 있어도 공식 권고에 쓸 수 없는지 확인함. */
  @Test
  void mediaAndUnknownRequireDeliberateExceptionAndCannotIssueOfficialAdvisories() {
    ObjectNode notice = localNotice();
    ObjectNode item = (ObjectNode) notice.at("/items/0");
    ObjectNode doc = (ObjectNode) item.at("/sources/0/sourceDocument");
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

  /** 미분류 안전정보의 예외 사유는 일반 콘텐츠만 수정할 때는 요구하지 않고 안전 초안을 제출할 때 검사하는지 확인함. */
  @Test
  void newPublicationRulesDoNotBlockGeneralEditsWithPreviouslyPublishedUnclassifiedSafety() {
    ObjectNode legacy = localNotice().put("revisionId", "2");
    ((tools.jackson.databind.node.ObjectNode) legacy.at("/items/0/sources/0/sourceDocument")).put("publisherType", "UNKNOWN");
    ObjectNode draft = (ObjectNode) json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,"photos":[],"contentItems":[],"safetyDraft":null}
        """);
    assertThat(validator.validate(draft, legacy)).extracting(Violation::code)
        .doesNotContain("EXCEPTION_REASON_REQUIRED");
    draft.set("safetyDraft", legacy);
    assertThat(validator.validate(draft, legacy)).extracting(Violation::code)
        .contains("EXCEPTION_REASON_REQUIRED");
  }

  /** 재확인 중으로 전환하려면 종료되지 않은 기존 공개 항목이 있고 근거가 그대로 유지되어야 함을 검증함. */
  @Test
  void recheckingOnlyPreservesTheActualPublishedClaimAndAllItsEvidence() {
    ObjectNode prior = localNotice();
    ((tools.jackson.databind.node.ObjectNode) prior.at("/items/0/sources/0/sourceDocument")).put("publisherType", "UNKNOWN");
    ObjectNode candidate = prior.deepCopy();
    ObjectNode item = (ObjectNode) candidate.at("/items/0");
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

  /** 출처가 상충할 때 같은 문서의 중복 등록은 인정하지 않고 서로 다른 확인 문서 두 건과 공개 요약을 요구하는지 확인함. */
  @Test
  void conflictingMaterialRequiresTwoDistinctCheckedDocumentsAndPublicSummary() {
    ObjectNode notice = localNotice();
    ObjectNode item = (ObjectNode) notice.at("/items/0");
    item.put("reliabilityStatus", "CONFLICT");
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactlyInAnyOrder("CONFLICT_SOURCES_REQUIRED", "CONFLICT_SUMMARY_REQUIRED");
    item.put("conflictSummary", "두 운영기관의 통제 종료 시각이 다름");
    ArrayNode sources = (ArrayNode) item.get("sources");
    ObjectNode second = (ObjectNode) sources.get(0).deepCopy();
    sources.add(second);
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("CONFLICT_SOURCES_REQUIRED");
    ((tools.jackson.databind.node.ObjectNode) second.get("sourceDocument")).put("url", "https://example.net/b");
    assertThat(validator.validateSafety(notice)).isEmpty();
  }

  /** 종료 처리 시 기한에 도달한 뒤의 검토를 요구하고 공식 권고는 정부 출처의 확인 시각을 따르는지 검증함. */
  @Test
  void explicitlyEndingAnItemRequiresAReviewAtOrAfterThePublishedDeadline() {
    ObjectNode notice = localNotice();
    ObjectNode item = (ObjectNode) notice.at("/items/0");
    item.put("reliabilityStatus", "ENDED");
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("END_REVIEW_REQUIRED");
    item.put("effectiveUntil", "2026-01-01T18:30:00+09:00");
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("END_REVIEW_REQUIRED");
    ((tools.jackson.databind.node.ObjectNode) item.at("/sources/0")).put("checkedAt", "2026-01-01T21:00:00+09:00");
    assertThat(validator.validateSafety(notice)).isEmpty();
    item.put("kind", "OFFICIAL_ADVISORY").put("exceptionReason", "운영기관 게시물도 검토함");
    ObjectNode govSource = (ObjectNode) item.at("/sources/0").deepCopy();
    ((tools.jackson.databind.node.ObjectNode) govSource.get("sourceDocument")).put("publisherType", "GOVERNMENT");
    govSource.put("checkedAt", "2026-01-01T17:00:00+09:00");
    ((tools.jackson.databind.node.ArrayNode) item.get("sources")).add(govSource);
    assertThat(validator.validateSafety(notice)).extracting(Violation::code)
        .containsExactly("END_REVIEW_REQUIRED");
    govSource.put("checkedAt", "2026-01-01T21:00:00+09:00");
    assertThat(validator.validateSafety(notice)).isEmpty();
  }
}
