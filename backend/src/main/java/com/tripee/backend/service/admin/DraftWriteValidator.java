package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.SafetyEvidence;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 저장 가능한 초안의 구조와 값 범위를 검사하고 위반한 요청 항목의 경로를 알려 줌. */
@Component
public class DraftWriteValidator {
  private static final Pattern EXCESS_PRECISION = Pattern.compile("[.][0-9]{7}");
  private static final Set<String> DRAFT_FIELDS =
      Set.of("nameKo", "nameEn", "coordinates", "tagline", "tagIds", "photos", "contentItems", "safetyDraft");
  private static final Set<String> CONTENT_KINDS =
      Set.of("EXPERIENCE", "CONSIDERATION", "VISIT_PERIOD", "ARRIVAL", "LOCAL_TRANSPORT");
  private static final Set<String> ILLUSTRATION_CODES = loadIllustrationCodes();
  private static final Set<String> SAFETY_REVIEW_FIELDS =
      Set.of("reliabilityStatus", "conflictSummary", "exceptionReason");

  /** 배포된 삽화 목록을 읽어 코드의 형식과 중복 여부를 확인하고 빈 목록을 거부함. */
  private static Set<String> loadIllustrationCodes() {
    try (InputStream input = new ClassPathResource("illustrations/catalog.json").getInputStream()) {
      HashSet<String> codes = new HashSet<>();
      for (JsonNode entry : new JsonMapper().readTree(input)) {
        JsonNode code = entry.path("code");
        if (!code.isString() || !code.asString().matches("[A-Z][A-Z0-9_]{0,29}") || !codes.add(code.asString())) {
          throw new IllegalStateException("삽화 목록에 잘못되거나 중복된 코드가 있습니다.");
        }
      }
      if (codes.isEmpty()) throw new IllegalStateException("삽화 목록이 비어 있습니다.");
      return Set.copyOf(codes);
    } catch (IOException failure) {
      throw new IllegalStateException("삽화 목록을 읽을 수 없습니다.", failure);
    }
  }

  /** 기본 정보, 태그, 사진, 콘텐츠를 검사하고 안전정보 초안이 있으면 함께 검증함. */
  public void validate(JsonNode draft) {
    objectFields(draft, DRAFT_FIELDS, "");
    validateBasicInfo(draft);
    validateTags(draft);
    validatePhotos(draft);
    validateContentItems(draft);
    JsonNode safety = draft.get("safetyDraft");
    if (!safety.isNull()) validateSafety(safety, "/safetyDraft");
  }

  private static void validateBasicInfo(JsonNode draft) {
    nullableText(draft.get("nameKo"), 150, "/nameKo");
    nullableText(draft.get("nameEn"), 150, "/nameEn");
    nullableText(draft.get("tagline"), 200, "/tagline");
    coordinates(draft.get("coordinates"));
  }

  /** 태그 ID의 형식을 확인하고 같은 태그가 두 번 연결되는 것을 막음. */
  private static void validateTags(JsonNode draft) {
    JsonNode tags = array(draft.get("tagIds"), "/tagIds");
    Set<Long> tagIds = new HashSet<>();
    for (int i = 0; i < tags.size(); i++) {
      if (!tagIds.add(id(tags.get(i), "/tagIds/" + i))) invalid("/tagIds/" + i, "태그가 중복됩니다.");
    }
  }

  /** 사진과 표시 순서의 중복을 검사하고 선택 입력인 초점 좌표는 두 축을 함께 받음. */
  private static void validatePhotos(JsonNode draft) {
    JsonNode photos = array(draft.get("photos"), "/photos");
    Set<Long> assets = new HashSet<>();
    Set<Integer> photoOrder = new HashSet<>();
    for (int i = 0; i < photos.size(); i++) {
      JsonNode photo = photos.get(i);
      String path = "/photos/" + i;
      objectFields(photo, Set.of("photoAssetId", "displayOrder", "altText", "caption"), Set.of("focusX", "focusY"), path);
      if (photo.has("focusX") != photo.has("focusY")) invalid(path, "사진 초점 좌표를 함께 입력해 주세요.");
      if (photo.has("focusX")) {
        for (String axis : List.of("focusX", "focusY")) {
          JsonNode coordinate = photo.get(axis);
          if (!coordinate.isIntegralNumber() || !coordinate.canConvertToInt()
              || coordinate.asInt() < 0 || coordinate.asInt() > 100)
            invalid(path + "/" + axis, "초점은 0부터 100 사이의 정수로 입력해 주세요.");
        }
      }
      if (!assets.add(id(photo.get("photoAssetId"), path + "/photoAssetId")))
        invalid(path + "/photoAssetId", "사진이 중복됩니다.");
      if (!photoOrder.add(positiveInt(photo.get("displayOrder"), path + "/displayOrder")))
        invalid(path + "/displayOrder", "표시 순서가 중복됩니다.");
      nullableText(photo.get("altText"), 500, path + "/altText");
      nullableText(photo.get("caption"), 1000, path + "/caption");
    }
  }

  /** 콘텐츠 ID와 종류별 표시 순서의 중복을 막고 대표 경험에만 삽화 코드를 허용함. */
  private static void validateContentItems(JsonNode draft) {
    JsonNode items = array(draft.get("contentItems"), "/contentItems");
    Set<Long> itemIds = new HashSet<>();
    Set<String> itemOrder = new HashSet<>();
    for (int i = 0; i < items.size(); i++) {
      JsonNode item = items.get(i);
      String path = "/contentItems/" + i;
      objectFields(item, Set.of("id", "kind", "title", "body", "displayOrder", "isSelected", "sources"),
          Set.of("illustrationCode"), path);
      if (!item.get("id").isNull() && !itemIds.add(id(item.get("id"), path + "/id")))
        invalid(path + "/id", "콘텐츠 ID가 중복됩니다.");
      String kind = text(item.get("kind"), path + "/kind");
      if (!CONTENT_KINDS.contains(kind)) invalid(path + "/kind", "콘텐츠 종류를 확인해 주세요.");
      if (item.has("illustrationCode")) {
        if (!kind.equals("EXPERIENCE")) invalid(path + "/illustrationCode", "대표 경험에만 삽화를 지정할 수 있습니다.");
        nullableEnum(item.get("illustrationCode"), ILLUSTRATION_CODES, path + "/illustrationCode");
      }
      if (!item.get("isSelected").isBoolean()) invalid(path + "/isSelected", "선정 여부를 확인해 주세요.");
      if (!itemOrder.add(kind + ":" + positiveInt(item.get("displayOrder"), path + "/displayOrder")))
        invalid(path + "/displayOrder", "같은 종류의 표시 순서가 중복됩니다.");
      nullableText(item.get("title"), 200, path + "/title");
      nullableText(item.get("body"), 3000, path + "/body");
      sources(item.get("sources"), path + "/sources", false);
    }
  }

  /** 독립 게시 본문의 최상위부터 검증하며 일반 초안과 재검토에도 같은 안전정보 입력 규칙을 적용함. */
  public void validateSafety(JsonNode safety) {
    validateSafety(safety, "");
  }

  /** 안전정보의 발령 상태, 유효 기간 및 출처 조합을 검증하고 요청 내 위치를 오류 경로에 반영함. */
  public void validateSafety(JsonNode safety, String prefix) {
    objectFields(safety, Set.of("reviewState", "items"), prefix);
    if (!Set.of("UNVERIFIED", "PARTIAL", "CHECKED").contains(text(safety.get("reviewState"), prefix + "/reviewState")))
      invalid(prefix + "/reviewState", "자료 검토 상태를 확인해 주세요.");
    Set<SafetyEvidence> evidence = new HashSet<>();
    Set<Integer> safetyOrder = new HashSet<>();
    JsonNode items = array(safety.get("items"), prefix + "/items");
    for (int i = 0; i < items.size(); i++) {
      JsonNode item = items.get(i);
      String path = prefix + "/items/" + i;
      objectFields(item, Set.of("kind", "assessment", "officialLevel", "scopeType", "originalScopeText",
          "cityCoverage", "cityScopeNote", "title", "body", "displayOrder", "effectiveFrom", "effectiveUntil", "sources"),
          SAFETY_REVIEW_FIELDS, path);
      if (item.has("reliabilityStatus") && !Set.of("ACTIVE", "RECHECKING", "CONFLICT", "ENDED")
          .contains(text(item.get("reliabilityStatus"), path + "/reliabilityStatus")))
        invalid(path + "/reliabilityStatus", "자료 상태를 확인해 주세요.");
      if (item.has("conflictSummary")) nullableText(item.get("conflictSummary"), 2000, path + "/conflictSummary");
      if (item.has("exceptionReason")) nullableText(item.get("exceptionReason"), 2000, path + "/exceptionReason");
      String kind = text(item.get("kind"), path + "/kind");
      String assessment = text(item.get("assessment"), path + "/assessment");
      String level = item.get("officialLevel").isNull() ? null : text(item.get("officialLevel"), path + "/officialLevel");
      if (!safetyOrder.add(positiveInt(item.get("displayOrder"), path + "/displayOrder")))
        invalid(path + "/displayOrder", "표시 순서가 중복됩니다.");
      if (!Set.of("OFFICIAL_ADVISORY", "LOCAL_CAUTION").contains(kind)) invalid(path + "/kind", "항목 종류를 확인해 주세요.");
      if (!(kind.equals("OFFICIAL_ADVISORY") && Set.of("ISSUED", "NOT_ISSUED").contains(assessment))
          && !(kind.equals("LOCAL_CAUTION") && assessment.equals("CAUTION")))
        invalid(path + "/assessment", "항목 종류에 맞는 발령 여부를 선택해 주세요.");
      if (assessment.equals("ISSUED")
          ? level == null || !Set.of("LEVEL_1", "LEVEL_2", "LEVEL_3", "LEVEL_4", "SPECIAL").contains(level)
          : level != null) invalid(path + "/officialLevel", "발령 여부에 맞는 경보 단계를 확인해 주세요.");
      nullableEnum(item.get("scopeType"), Set.of("COUNTRY_WIDE", "REGION", "CITY", "SPECIFIC_PLACE"), path + "/scopeType");
      nullableEnum(item.get("cityCoverage"), Set.of("WHOLE_CITY", "PART_OF_CITY"), path + "/cityCoverage");
      nullableText(item.get("originalScopeText"), 4000, path + "/originalScopeText");
      nullableText(item.get("cityScopeNote"), 4000, path + "/cityScopeNote");
      nullableText(item.get("title"), 200, path + "/title");
      nullableText(item.get("body"), 3000, path + "/body");
      Instant from = instant(item.get("effectiveFrom"), path + "/effectiveFrom");
      Instant until = instant(item.get("effectiveUntil"), path + "/effectiveUntil");
      if (from != null && until != null && !until.isAfter(from)) invalid(path + "/effectiveUntil", "종료 시각은 시작 시각보다 늦어야 합니다.");
      JsonNode links = item.get("sources");
      sources(links, path + "/sources", true);
      for (int j = 0; j < links.size(); j++) {
        JsonNode link = links.get(j);
        if ("RECHECKING".equals(item.path("reliabilityStatus").asString(""))
            && "CONFIRM".equals(link.get("reviewAction").asString()))
          invalid(path + "/sources/" + j + "/reviewAction", "재확인 중인 출처는 이전 확인 기록을 유지해 주세요.");
        if (!evidence.add(SafetyEvidence.from(item, link))) {
          invalid(path + "/sources/" + j + "/sourceDocumentId", "같은 안전정보의 근거가 중복됩니다.");
        }
      }
    }
  }

  /** 중복 출처를 거부하고 새로 확인하는 출처에는 근거 메모를 요구함. */
  private static void sources(JsonNode sourceList, String path, boolean safety) {
    Set<Long> ids = new HashSet<>();
    JsonNode sources = array(sourceList, path);
    for (int i = 0; i < sources.size(); i++) {
      JsonNode source = sources.get(i);
      String entry = path + "/" + i;
      objectFields(source, Set.of("sourceDocumentId", "evidenceNote", "reviewAction"),
          safety ? Set.of("evidenceExcerpt") : Set.of(), entry);
      if (source.has("evidenceExcerpt")) nullableText(source.get("evidenceExcerpt"), 4000, entry + "/evidenceExcerpt");
      if (!ids.add(id(source.get("sourceDocumentId"), entry + "/sourceDocumentId")))
        invalid(entry + "/sourceDocumentId", "출처가 중복됩니다.");
      nullableText(source.get("evidenceNote"), 4000, entry + "/evidenceNote");
      String action = text(source.get("reviewAction"), entry + "/reviewAction");
      if (!Set.of("KEEP", "CONFIRM").contains(action)) invalid(entry + "/reviewAction", "검토 동작을 확인해 주세요.");
      if (action.equals("CONFIRM") && source.get("evidenceNote").isNull()) invalid(entry + "/evidenceNote", "확인할 근거 메모가 필요합니다.");
    }
  }

  /** 좌표가 있으면 위도와 경도를 함께 받고 각 축의 허용 범위를 확인함. */
  private static void coordinates(JsonNode coordinates) {
    if (coordinates.isNull()) return;
    objectFields(coordinates, Set.of("latitude", "longitude"), "/coordinates");
    for (String field : List.of("latitude", "longitude")) {
      JsonNode value = coordinates.get(field);
      String path = "/coordinates/" + field;
      if (!value.isNumber()) invalid(path, "좌표 숫자를 입력해 주세요.");
      int max = field.equals("latitude") ? 90 : 180;
      if (value.decimalValue().abs().compareTo(BigDecimal.valueOf(max)) > 0)
        invalid(path, "좌표 범위를 확인해 주세요.");
    }
  }

  private static JsonNode array(JsonNode value, String path) {
    if (value == null || !value.isArray()) invalid(path, "배열을 입력해 주세요.");
    return value;
  }

  private static void objectFields(JsonNode value, Set<String> fields, String path) {
    objectFields(value, fields, Set.of(), path);
  }

  /** 필수 필드 누락과 미지원 필드를 정렬된 순서로 검사하고 JSON Pointer에 쓰일 이름을 이스케이프함. */
  private static void objectFields(JsonNode value, Set<String> fields, Set<String> optional, String path) {
    if (value == null || !value.isObject()) invalid(path, "입력 항목을 확인해 주세요.");
    for (String field : fields.stream().sorted().toList()) {
      if (!value.has(field)) invalid(path + "/" + field, "필수 요청 항목이 누락되었습니다.");
    }
    for (String field : value.propertyNames().stream().sorted().toList()) {
      if (!fields.contains(field) && !optional.contains(field)) invalid(path + "/" + field.replace("~", "~0").replace("/", "~1"), "지원하지 않는 입력 항목입니다.");
    }
  }

  /** 문자열로 전달된 식별자의 표기와 양의 정수 범위를 검사함. */
  static long id(JsonNode value, String path) {
    String raw = text(value, path);
    try {
      if (!raw.matches("[1-9][0-9]{0,18}")) invalid(path, "ID 형식을 확인해 주세요.");
      return Long.parseLong(raw);
    } catch (NumberFormatException invalidId) {
      invalid(path, "ID 범위를 확인해 주세요.");
      return 0;
    }
  }

  private static int positiveInt(JsonNode value, String path) {
    if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 1) invalid(path, "1 이상의 정수 순서를 입력해 주세요.");
    return value.asInt();
  }

  private static String text(JsonNode value, String path) {
    if (!value.isString()) invalid(path, "문자열을 입력해 주세요.");
    return value.asString();
  }

  /** 값이 {@code null}이면 허용하고 문자열이면 공백과 최대 길이를 검사함. */
  private static void nullableText(JsonNode value, int max, String path) {
    if (value.isNull()) return;
    String text = text(value, path);
    if (text.isBlank() || text.codePointCount(0, text.length()) > max) invalid(path, "공백이 아닌 " + max + "자 이하 문구를 입력해 주세요.");
  }

  private static void nullableEnum(JsonNode value, Set<String> allowed, String path) {
    if (!value.isNull() && !allowed.contains(text(value, path))) invalid(path, "허용된 항목을 선택해 주세요.");
  }

  /** 시간대가 지정된 시각만 허용하고 소수 초 정밀도를 마이크로초까지 제한함. */
  private static Instant instant(JsonNode value, String path) {
    if (value.isNull()) return null;
    String raw = text(value, path);
    // DB에서 두 시각이 같은 마이크로초로 반올림되기 전에 원문의 자릿수를 확인한다.
    if (EXCESS_PRECISION.matcher(raw).find()) invalid(path, "소수 초는 6자리까지 입력해 주세요.");
    try {
      return OffsetDateTime.parse(raw).toInstant();
    } catch (DateTimeParseException invalidTime) {
      invalid(path, "시간대가 포함된 시각을 입력해 주세요.");
      return null;
    }
  }

  private static void invalid(String path, String message) {
    throw ApiException.validation(path, message);
  }
}
