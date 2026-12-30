package com.tripee.backend.admin;

import com.tripee.backend.service.admin.DraftWriteValidator;
import com.tripee.backend.common.exception.ApiException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

/** 도시 초안과 안전정보의 필드별 허용값, 항목 간 제약과 오류 경로를 검증함. */
@Tag("service")
class DraftWriteValidatorTest {
  private final JsonMapper json = new JsonMapper();
  private final DraftWriteValidator validator = new DraftWriteValidator();

  /**
   * 검증하려는 항목만 바꿀 수 있도록 필수 키와 빈 배열을 갖춘 초안을 생성함.
   *
   * @return 테스트마다 새로 만든 수정 가능한 초안
   */
  private ObjectNode draft() {
    return (ObjectNode) json.readTree("""
        {"nameKo":null,"nameEn":null,"coordinates":null,"tagline":null,
         "tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
  }

  /** 필수 필드 누락, 특수문자가 포함된 미등록 필드, 중복 태그와 좌표 오류의 위치를 JSON 포인터로 구별하는지 확인함. */
  @Test
  void fieldPointersDistinguishMissingUnknownAndDuplicateInputs() {
    ObjectNode input = draft();
    input.remove("photos");
    assertPath(input, "/photos");
    input.putArray("photos");
    input.put("unexpected/~field", true);
    assertPath(input, "/unexpected~1~0field");
    input.remove("unexpected/~field");
    input.putArray("tagIds").add("1").add("1");
    assertPath(input, "/tagIds/1");
    input.putArray("tagIds");
    input.putObject("coordinates").put("latitude", 91).put("longitude", 135);
    assertPath(input, "/coordinates/latitude");
    input.putObject("coordinates").put("latitude", 35).put("longitude", 181);
    assertPath(input, "/coordinates/longitude");
  }

  /** 동일한 안전정보 검토 상태 오류라도 독립 게시, 초안 저장, 재검토 요청의 본문 위치에 맞게 표시하는지 확인함. */
  @Test
  void safetyErrorsRetainStandaloneDraftAndReviewRequestLocations() {
    JsonNode safety = json.readTree("{\"reviewState\":\"INVALID\",\"items\":[]}");
    assertThatThrownBy(() -> validator.validateSafety(safety)).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.violations().getFirst().path()).isEqualTo("/reviewState"));
    ObjectNode input = draft();
    input.set("safetyDraft", safety);
    assertPath(input, "/safetyDraft/reviewState");
    assertThatThrownBy(() -> validator.validateSafety(safety, "/safety")).isInstanceOfSatisfying(ApiException.class,
        e -> assertThat(e.violations().getFirst().path()).isEqualTo("/safety/reviewState"));
  }

  /**
   * 초안 검증 오류가 422 상태와 지정한 필드 경로, 비어 있지 않은 메시지 한 건을 포함하는지 확인함.
   *
   * @param input 검증에 실패할 필드가 있는 초안
   * @param path 위반 항목에 표시되어야 하는 JSON Pointer
   */
  private void assertPath(ObjectNode input, String path) {
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOfSatisfying(ApiException.class, e -> {
      assertThat(e.status().value()).isEqualTo(422);
      assertThat(e.violations()).hasSize(1);
      assertThat(e.violations().getFirst().path()).isEqualTo(path);
      assertThat(e.violations().getFirst().message()).isNotBlank();
    });
  }

  /**
   * 세 가지 검토 상태에서 안전정보 단독 입력과 초안 내 입력이 모두 허용되고 정의되지 않은 필드는 거부되는지 확인함.
   *
   * @param state 독립 게시와 일반 초안에서 같은 입력 규칙을 적용할 안전정보 검토 상태
   */
  @ParameterizedTest
  @ValueSource(strings = {"UNVERIFIED", "PARTIAL", "CHECKED"})
  void validatesStandaloneSafetyWithoutSyntheticDraftFields(String state) {
    ObjectNode safety = json.createObjectNode().put("reviewState", state);
    safety.putArray("items");
    assertThatCode(() -> validator.validateSafety(safety)).doesNotThrowAnyException();
    ObjectNode combined = draft();
    combined.set("safetyDraft", safety);
    assertThatCode(() -> validator.validate(combined)).doesNotThrowAnyException();
    safety.put("unexpected", true);
    assertThatThrownBy(() -> validator.validateSafety(safety)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> validator.validate(combined)).isInstanceOf(ApiException.class);
  }

  /** 안전정보 단독 요청에는 본문이 필수이고 도시 초안에는 안전정보를 null로 둘 수 있는지 확인함. */
  @Test
  void rejectsMissingStandaloneSafetyButAllowsUnmodifiedSafetyInDraft() {
    assertThatThrownBy(() -> validator.validateSafety(null)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> validator.validateSafety(json.nullNode())).isInstanceOf(ApiException.class);
    assertThatCode(() -> validator.validate(draft())).doesNotThrowAnyException();
  }

  /** 재확인 중인 안전정보는 단독 입력과 초안 모두 기존 출처 확인 유지가 허용되고 새 확인 처리는 거부되는지 확인함. */
  @Test
  void recheckingPreservesExistingSourceConfirmationInBothEditingFlows() {
    JsonNode safety = json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION",
        "officialLevel":null,"scopeType":"CITY","originalScopeText":null,"cityCoverage":"WHOLE_CITY",
        "cityScopeNote":null,"title":"Weather","body":"Road closures","displayOrder":1,
        "effectiveFrom":null,"effectiveUntil":null,"reliabilityStatus":"RECHECKING",
        "conflictSummary":null,"exceptionReason":null,
        "sources":[{"sourceDocumentId":"1","evidenceNote":"Last bulletin",
        "evidenceExcerpt":"Pass closed","reviewAction":"KEEP"}]}]}
        """);
    ObjectNode combined = draft();
    combined.set("safetyDraft", safety);
    assertThatCode(() -> validator.validateSafety(safety)).doesNotThrowAnyException();
    assertThatCode(() -> validator.validate(combined)).doesNotThrowAnyException();

    ObjectNode source = (ObjectNode) safety.get("items").get(0).get("sources").get(0);
    source.put("reviewAction", "CONFIRM");
    assertThatThrownBy(() -> validator.validateSafety(safety)).isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> validator.validate(combined)).isInstanceOf(ApiException.class);
  }

  /**
   * 위도와 경도의 양쪽 경계값과 원점이 유효한 좌표로 인정되는지 확인함.
   *
   * @param latitude 허용 범위의 경계에 있는 위도
   * @param longitude 허용 범위의 경계에 있는 경도
   */
  @ParameterizedTest
  @CsvSource({"-90,-180", "90,180", "0,0"})
  void acceptsCoordinateBoundaries(double latitude, double longitude) {
    ObjectNode input = draft();
    input.putObject("coordinates").put("latitude", latitude).put("longitude", longitude);
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
  }

  /**
   * 위도나 경도가 허용 범위를 0.000001도라도 벗어나면 입력을 거부하는지 확인함.
   *
   * @param latitude 좌표 범위 검증에 사용할 위도
   * @param longitude 좌표 범위 검증에 사용할 경도
   */
  @ParameterizedTest
  @CsvSource({"-90.000001,0", "90.000001,0", "0,-180.000001", "0,180.000001"})
  void rejectsCoordinatesOutsideBoundaries(double latitude, double longitude) {
    ObjectNode input = draft();
    input.putObject("coordinates").put("latitude", latitude).put("longitude", longitude);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /** 태그 ID로 bigint 최댓값은 허용하고 범위를 넘는 값, 중복 ID와 0은 거부하는지 확인함. */
  @Test
  void acceptsBigintMaximumAndRejectsOverflowDuplicateAndZero() {
    ObjectNode input = draft();
    input.putArray("tagIds").add("9223372036854775807");
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    input.putArray("tagIds").add("9223372036854775808");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    input.putArray("tagIds").add("1").add("1");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    input.putArray("tagIds").add("0");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /** 한글 도시명은 150자까지 허용하고 사진 배열을 누락하면 검증에 실패하는지 확인함. */
  @Test
  void checksUnicodeCharacterLimitAndRequiredArrays() {
    ObjectNode input = draft();
    input.put("nameKo", "가".repeat(150));
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    input.put("nameKo", "가".repeat(151));
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    ObjectNode missing = draft();
    missing.remove("photos");
    assertThatThrownBy(() -> validator.validate(missing)).isInstanceOf(ApiException.class);
  }

  /** 안전정보 유효 기간의 시작 시각과 종료 시각이 같으면 초안 검증에 실패하는지 확인함. */
  @Test
  void rejectsInvalidSafetyPeriodAndUnconfirmedEvidence() {
    ObjectNode input = draft();
    input.set("safetyDraft", json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION",
        "officialLevel":null,"scopeType":null,"originalScopeText":null,"cityCoverage":null,
        "cityScopeNote":null,"title":null,"body":null,"displayOrder":1,
        "effectiveFrom":"2026-01-01T00:00:00Z","effectiveUntil":"2026-01-01T00:00:00Z",
        "sources":[]}]}
        """));
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /**
   * 태그 ID에 공백, 음수, 앞자리 0, 소수나 범위를 벗어난 정수를 입력하면 거부하는지 확인함.
   *
   * @param id 형식이나 값의 범위가 잘못된 태그 ID
   */
  @ParameterizedTest
  @ValueSource(strings = {"", " ", "-1", "01", "1.0", "9223372036854775808"})
  void rejectsMalformedTagIds(String id) {
    ObjectNode input = draft();
    input.putArray("tagIds").add(id);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /** 사진 ID와 표시 순서의 중복을 막고 표시 순서가 0인 사진도 거부하는지 확인함. */
  @Test
  void checksDuplicatePhotoIdsAndDisplayOrder() {
    ObjectNode input = draft();
    ArrayNode photos = input.putArray("photos");
    photos.add(json.readTree("{\"photoAssetId\":\"1\",\"displayOrder\":1,\"altText\":null,\"caption\":null}"));
    photos.add(json.readTree("{\"photoAssetId\":\"2\",\"displayOrder\":2,\"altText\":null,\"caption\":null}"));
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    ((ObjectNode) photos.get(1)).put("displayOrder", 1);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    ((ObjectNode) photos.get(1)).put("displayOrder", 2).put("photoAssetId", "1");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    ((ObjectNode) photos.get(1)).put("photoAssetId", "2").put("displayOrder", 0);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /** 출처 확인에는 근거 메모가 필요하고 기존 확인을 유지할 때도 한 항목에 같은 출처를 중복 연결할 수 없는지 확인함. */
  @Test
  void evidenceMustBeConfirmedWithNotesAndCannotRepeatSources() {
    ObjectNode input = draft();
    input.putArray("contentItems").add(json.readTree("""
        {"id":null,"kind":"EXPERIENCE","title":"제목","body":"내용","displayOrder":1,
         "isSelected":true,"sources":[{"sourceDocumentId":"1","evidenceNote":"확인","reviewAction":"CONFIRM"}]}
        """));
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    ObjectNode item = (ObjectNode) input.get("contentItems").get(0);
    ObjectNode source = (ObjectNode) item.get("sources").get(0);
    source.putNull("evidenceNote");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    source.put("reviewAction", "KEEP");
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    ((tools.jackson.databind.node.ArrayNode) item.get("sources")).add(source.deepCopy());
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /**
   * 공식 여행경보와 현지 주의사항의 유형에 맞는 평가 및 경보 단계 조합만 허용하는지 확인함.
   *
   * @param kind 공식 여행경보 또는 현지 주의사항 유형
   * @param assessment 유형별 발령 여부나 주의 평가
   * @param level 공식 경보 단계로, {@code NONE}이면 null을 유지함
   * @param valid 해당 조합이 검증을 통과해야 하는지 여부
   */
  @ParameterizedTest
  @CsvSource({"OFFICIAL_ADVISORY,ISSUED,LEVEL_1,true", "OFFICIAL_ADVISORY,NOT_ISSUED,NONE,true",
      "LOCAL_CAUTION,CAUTION,NONE,true", "OFFICIAL_ADVISORY,ISSUED,NONE,false",
      "OFFICIAL_ADVISORY,NOT_ISSUED,LEVEL_1,false", "LOCAL_CAUTION,ISSUED,LEVEL_1,false"})
  void validatesSafetyKindAssessmentAndOfficialLevel(String kind, String assessment, String level, boolean valid) {
    ObjectNode input = draft();
    ObjectNode safety = (ObjectNode) json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION",
        "officialLevel":null,"scopeType":null,"originalScopeText":null,"cityCoverage":null,
        "cityScopeNote":null,"title":null,"body":null,"displayOrder":1,
        "effectiveFrom":null,"effectiveUntil":null,"sources":[]}]}
        """);
    ObjectNode item = (ObjectNode) safety.get("items").get(0);
    item.put("kind", kind).put("assessment", assessment);
    if (!level.equals("NONE")) item.put("officialLevel", level);
    input.set("safetyDraft", safety);
    if (valid) assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    else assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /** 불완전한 좌표와 문자열 위도, 미등록 필드를 거부하고 소개 문구에 200자 제한을 적용하는지 확인함. */
  @Test
  void rejectsMalformedCoordinatesAndUnexpectedFields() {
    ObjectNode input = draft();
    input.putObject("coordinates").put("latitude", 1);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    input.putObject("coordinates").put("latitude", "35").put("longitude", 135);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    input.putNull("coordinates").put("unexpected", true);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    input.remove("unexpected");
    input.put("tagline", "가".repeat(200));
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    input.put("tagline", "가".repeat(201));
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /** 경험 항목끼리 삽화 코드를 공유하거나 지울 수 있고 도착 안내에는 삽화 필드 자체를 허용하지 않는지 확인함. */
  @Test
  void acceptsRepeatedCatalogCodesAndExplicitRemovalOnlyForExperiences() {
    ObjectNode input = draft();
    ArrayNode items = input.putArray("contentItems");
    ObjectNode item = (ObjectNode) json.readTree("""
        {"id":null,"kind":"EXPERIENCE","title":null,"body":null,"displayOrder":1,
         "isSelected":true,"sources":[],"illustrationCode":"EIFFEL_TOWER"}
        """);
    items.add(item);
    items.add(item.deepCopy().put("displayOrder", 2));
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    item.putNull("illustrationCode");
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    item.put("kind", "ARRIVAL");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    item.put("illustrationCode", "MARKET");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    item.put("kind", "EXPERIENCE");
    for (String code : new String[]{"", "market", " MARKET", "UNKNOWN_CODE", "../MARKET.svg"}) {
      item.put("illustrationCode", code);
      assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    }
    item.put("illustrationCode", 1);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /** 콘텐츠 종류와 선택 여부의 자료형을 검사하고 항목 ID와 표시 순서가 다른 두 항목을 허용하는지 확인함. */
  @Test
  void checksContentKindSelectionOrderAndIdentifiers() {
    ObjectNode input = draft();
    ArrayNode items = input.putArray("contentItems");
    items.add(json.readTree("""
        {"id":"1","kind":"EXPERIENCE","title":"제목","body":"본문","displayOrder":1,"isSelected":true,"sources":[]}
        """));
    ObjectNode item = (ObjectNode) items.get(0);
    item.put("kind", "INVALID");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    item.put("kind", "EXPERIENCE").put("isSelected", "true");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    item.put("isSelected", true);
    items.add(item.deepCopy());
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    ((ObjectNode) items.get(1)).put("id", "2");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    ((ObjectNode) items.get(1)).put("displayOrder", 2);
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
  }

  /** 안전정보 적용 범위와 검토 상태를 검사하고 유효 기간을 비우는 것은 허용하되 날짜 오류나 역전은 거부하는지 확인함. */
  @Test
  void validatesSafetyDatesScopeAndEvidence() {
    ObjectNode input = draft();
    JsonNode safety = json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION",
        "officialLevel":null,"scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
        "cityScopeNote":"전역","title":"제목","body":"내용","displayOrder":1,
        "effectiveFrom":"2026-01-01T00:00:00Z","effectiveUntil":"2026-01-02T00:00:00Z",
        "sources":[{"sourceDocumentId":"1","evidenceNote":"확인","reviewAction":"CONFIRM"}]}]}
        """);
    input.set("safetyDraft", safety);
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    ObjectNode item = (ObjectNode) safety.get("items").get(0);
    item.put("scopeType", "INVALID");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    item.put("scopeType", "CITY").put("cityCoverage", "INVALID");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    item.put("cityCoverage", "WHOLE_CITY").put("effectiveFrom", "invalid-date");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    item.put("effectiveFrom", "2026-01-03T00:00:00Z");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    item.putNull("effectiveFrom").putNull("effectiveUntil");
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    ((ObjectNode) safety).put("reviewState", "UNKNOWN");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /**
   * 필수 배열인 태그, 사진, 콘텐츠 중 하나를 null로 입력하면 검증 오류를 반환하는지 확인함.
   *
   * @param field 배열 대신 null을 넣어 검증할 필수 필드명
   */
  @ParameterizedTest
  @ValueSource(strings = {"tagIds", "photos", "contentItems"})
  void rejectsNullRequiredCollections(String field) {
    ObjectNode input = draft();
    input.putNull(field);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOfSatisfying(ApiException.class,
        error -> org.assertj.core.api.Assertions.assertThat(error.code()).isEqualTo("VALIDATION_FAILED"));
  }

  /**
   * 한영 도시명과 소개 문구에 null은 허용하고 공백 문자열과 숫자는 거부하는지 확인함.
   *
   * @param field null, 공백, 숫자를 차례로 대입할 선택 문구의 필드명
   */
  @ParameterizedTest
  @ValueSource(strings = {"nameKo", "nameEn", "tagline"})
  void acceptsNullOptionalTextButRejectsBlankAndNonString(String field) {
    ObjectNode input = draft();
    input.putNull(field);
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    input.put(field, " ");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    input.put(field, 123);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
  }

  /** 좌표 전체는 null일 수 있지만 좌표 객체를 입력했다면 위도와 경도가 모두 필요한지 확인함. */
  @Test
  void requiresBothCoordinatesWhenCoordinateObjectIsPresent() {
    ObjectNode input = draft();
    input.putObject("coordinates").putNull("latitude").put("longitude", 135);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    input.putObject("coordinates").put("latitude", 35).putNull("longitude");
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    input.putNull("coordinates");
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
  }

  /** 사진 표시 순서는 정수 범위로 제한하고 대체 문구 500자와 설명 1천 자까지 허용하는지 확인함. */
  @Test
  void validatesPhotoOrderIntegerRangeAndOptionalTextBoundaries() {
    ObjectNode input = draft();
    ObjectNode photo = input.putArray("photos").addObject().put("photoAssetId", "1").put("displayOrder", 1)
        .putNull("altText").putNull("caption");
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
    photo.put("displayOrder", 1.5);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    photo.put("displayOrder", 2147483648L);
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    photo.put("displayOrder", 1).put("altText", "가".repeat(501));
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    photo.put("altText", "가".repeat(500)).put("caption", "나".repeat(1001));
    assertThatThrownBy(() -> validator.validate(input)).isInstanceOf(ApiException.class);
    photo.put("caption", "나".repeat(1000));
    assertThatCode(() -> validator.validate(input)).doesNotThrowAnyException();
  }
}
