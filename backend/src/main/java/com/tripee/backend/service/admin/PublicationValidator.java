package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.Violation;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.time.OffsetDateTime;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** 초안 저장보다 엄격한 공개 요건을 적용하고 게시를 가로막는 모든 위반 항목을 수집함. */
@Component
public class PublicationValidator {
  /** 공식 여행경보 외의 자료에서 별도 예외 사유 없이 근거로 인정하는 발행 기관 유형임. */
  private static final Set<String> INSTITUTIONS = Set.of("GOVERNMENT", "OPERATOR", "TOURISM");
  /** 재확인 중인 항목이 이전 공개본과 동일한지 대조할 필드임. 표시 순서와 신뢰 상태 자체는 비교에서 제외함. */
  private static final List<String> REVIEWED_FIELDS = List.of("kind", "assessment", "officialLevel", "scopeType",
      "originalScopeText", "cityCoverage", "cityScopeNote", "title", "body", "effectiveFrom",
      "effectiveUntil", "conflictSummary", "exceptionReason", "sources");
  /**
   * 필수 정보, 사진 권리, 선정한 콘텐츠와 출처를 검사하고 게시에 적용될 안전정보를 검증함.
   *
   * @param draft 저장된 도시 초안과 사진 권리·출처 검토 상태
   * @param publishedSafety 비교 기준이 되는 현재 공개 안전정보
   * @return 필수 정보와 게시 근거의 위반 목록, 게시 기준을 모두 충족하면 빈 목록
   */
  public List<Violation> validate(JsonNode draft, JsonNode publishedSafety) {
    List<Violation> errors = new ArrayList<>();
    for (String field : List.of("nameKo", "nameEn", "coordinates", "tagline")) {
      if (draft.get(field).isNull()) add(errors, "/" + field, "REQUIRED", "게시할 필수 정보입니다.");
    }
    boolean usablePhoto = false;
    int index = 0;
    for (JsonNode photo : draft.get("photos")) {
      if (photo.get("altText").isNull()) add(errors, "/photos/" + index + "/altText", "REQUIRED", "대체 텍스트가 필요합니다.");
      JsonNode asset = photo.get("asset");
      if (!asset.hasNonNull("blockedAt")) {
        if (!asset.hasNonNull("rightsCheckedAt")) add(errors, "/photos/" + index, "RIGHTS_UNCHECKED", "사진 권리를 확인해 주세요.");
        else usablePhoto = true;
      }
      index++;
    }
    if (!usablePhoto) add(errors, "/photos", "REQUIRED", "공개 가능한 사진이 한 장 이상 필요합니다.");
    Set<String> required = new HashSet<>(Set.of("EXPERIENCE", "VISIT_PERIOD", "ARRIVAL", "LOCAL_TRANSPORT"));
    index = 0;
    for (JsonNode item : draft.get("contentItems")) {
      if (item.get("isSelected").asBoolean()) {
        required.remove(item.get("kind").asString());
        if (item.get("title").isNull() || item.get("body").isNull())
          add(errors, "/contentItems/" + index, "REQUIRED", "선정한 콘텐츠의 제목과 본문을 입력해 주세요.");
        if (!hasVerifiedSource(item)) add(errors, "/contentItems/" + index + "/sources", "SOURCE_UNCHECKED", "검토한 출처가 필요합니다.");
      }
      index++;
    }
    for (String kind : required) add(errors, "/contentItems", "REQUIRED_" + kind, "필수 콘텐츠가 필요합니다.");
    // 일반 콘텐츠만 수정한 경우 이미 게시한 옛 안전 자료를 새 분류로 판정하지 않음.
    boolean hasSafetyDraft = draft.hasNonNull("safetyDraft");
    JsonNode effectiveSafety = hasSafetyDraft ? draft.get("safetyDraft") : publishedSafety;
    errors.addAll(validateSafety(effectiveSafety, publishedSafety, "/safetyDraft", hasSafetyDraft || !publishedSafety.hasNonNull("revisionId")));
    return errors;
  }

  /**
   * 이전 공개본 없이 안전정보를 검증하고 초안 내부 경로로 위반 사유를 반환함.
   *
   * @param safety 검토 상태와 안전 항목, 각 항목의 출처 정보
   * @return 초안 내부 경로로 표시한 위반 목록, 조건을 모두 충족하면 빈 목록
   */
  public List<Violation> validateSafety(JsonNode safety) {
    return validateSafety(safety, null, "/safetyDraft", true);
  }

  /**
   * 독립 게시용 안전정보를 이전 공개본과 비교하고 요청 본문 기준의 경로로 오류를 반환함.
   *
   * @param safety 독립 게시할 안전정보와 출처의 검토 결과
   * @param publishedSafety 비교 기준이 되는 현재 공개 안전정보
   * @return 안전정보 본문 기준 경로의 위반 목록, 조건을 모두 충족하면 빈 목록
   */
  public List<Violation> validateSafety(JsonNode safety, JsonNode publishedSafety) {
    return validateSafety(safety, publishedSafety, "", true);
  }

  /**
   * 검토 상태와 필수 항목을 검사하고 근거 재검증이 필요한 경우 재확인 중인 자료를 별도로 대조함.
   *
   * @param safety 실제 게시 검증에 사용할 안전정보
   * @param publishedSafety 재확인 항목 대조에 사용할 이전 안전정보, 없으면 {@code null}
   * @param prefix 위반 항목 경로 앞에 붙일 요청 내 위치
   * @param reviewEvidence 현재 분류로 출처의 신뢰 상태까지 재검사할지 여부
   * @return 검토 상태와 출처·적용 범위에 대한 위반 목록
   */
  private List<Violation> validateSafety(JsonNode safety, JsonNode publishedSafety, String prefix, boolean reviewEvidence) {
    List<Violation> errors = new ArrayList<>();
    String state = safety.get("reviewState").asString();
    JsonNode items = safety.get("items");
    if ("UNVERIFIED".equals(state) && !items.isEmpty())
      add(errors, prefix + "/items", "SAFETY_UNVERIFIED", "안전정보를 검토해 주세요.");
    if ("PARTIAL".equals(state) && items.isEmpty())
      add(errors, prefix + "/items", "REQUIRED", "검토한 안전정보가 필요합니다.");
    boolean official = false;
    int index = 0;
    for (JsonNode item : items) {
      if ("OFFICIAL_ADVISORY".equals(item.get("kind").asString())) official = true;
      for (String field : List.of("title", "body", "scopeType", "originalScopeText", "cityCoverage", "cityScopeNote")) {
        if (item.get(field).isNull()) add(errors, prefix + "/items/" + index + "/" + field, "REQUIRED", "안전정보를 입력해 주세요.");
      }
      boolean verified = hasVerifiedSource(item);
      if (!verified) add(errors, prefix + "/items/" + index + "/sources", "SOURCE_UNCHECKED", "검토한 출처가 필요합니다.");
      if (reviewEvidence && verified) {
        String path = prefix + "/items/" + index;
        if ("RECHECKING".equals(item.path("reliabilityStatus").asString(""))) {
          if (!matchesPublishedEvidence(item, publishedSafety)) {
            add(errors, path, "RECHECK_PREVIOUS_REQUIRED", "재확인 중에는 직전 공개 문안과 확인했던 출처를 그대로 유지해 주세요.");
          }
        } else {
          validateEvidence(item, path, errors);
        }
      }
      index++;
    }
    if ("CHECKED".equals(state) && !official)
      add(errors, prefix + "/items", "OFFICIAL_REQUIRED", "공식 안전정보 확인이 필요합니다.");
    return errors;
  }

  /**
   * 확인 시각과 근거 메모가 모두 있는 출처가 하나 이상인지 검사함.
   *
   * @param item 게시할 일반 콘텐츠 또는 안전 항목
   * @return 확인 시각과 근거가 모두 있는 출처를 한 건이라도 찾으면 {@code true}
   */
  private static boolean hasVerifiedSource(JsonNode item) {
    for (JsonNode source : item.get("sources")) {
      if (!source.get("checkedAt").isNull() && !source.get("evidenceNote").isNull()) return true;
    }
    return false;
  }

  /**
   * 재확인 중인 항목의 문안과 출처가 직전 공개본의 활성 또는 재확인 중인 항목과 같은지 비교함.
   *
   * @param item 재확인 중으로 표시하려는 안전 항목
   * @param publishedSafety 직전 공개 안전정보, 없으면 {@code null}
   * @return 재사용 가능한 기존 자료와 검토 대상 필드가 모두 같으면 {@code true}
   */
  private static boolean matchesPublishedEvidence(JsonNode item, JsonNode publishedSafety) {
    if (publishedSafety == null) return false;
    for (JsonNode prior : publishedSafety.path("items")) {
      String priorStatus = prior.path("reliabilityStatus").asString("ACTIVE");
      if (Set.of("ACTIVE", "RECHECKING").contains(priorStatus)
          && REVIEWED_FIELDS.stream().allMatch(field -> prior.path(field).equals(item.path(field)))) return true;
    }
    return false;
  }

  /**
   * 출처의 발행 기관을 확인하고 상충 자료에는 복수 원문과 요약을, 종료 자료에는 종료 시각 또는 그 이후의 확인 기록을 요구함.
   *
   * @param item 발령 기관과 신뢰 상태를 검토할 안전 항목
   * @param path 위반한 입력을 가리키는 JSON Pointer
   * @param errors 발견한 위반 항목을 추가할 목록
   */
  private static void validateEvidence(JsonNode item, String path, List<Violation> errors) {
    String status = item.hasNonNull("reliabilityStatus") ? item.get("reliabilityStatus").asString() : "ACTIVE";
    Set<String> urls = new HashSet<>();
    Set<String> publishers = new HashSet<>();
    boolean official = item.get("kind").asString().equals("OFFICIAL_ADVISORY");
    boolean exception = item.hasNonNull("exceptionReason");
    Instant until = item.hasNonNull("effectiveUntil")
        ? OffsetDateTime.parse(item.get("effectiveUntil").asString()).toInstant() : null;
    boolean reviewedAfterEnd = false;
    for (JsonNode source : item.get("sources")) {
      if (!source.hasNonNull("checkedAt") || !source.hasNonNull("evidenceNote")) continue;
      JsonNode document = source.path("sourceDocument");
      // 같은 원문의 서로 다른 위치를 가리키는 링크는 상충 자료의 독립된 두 출처로 세지 않음.
      if (document.hasNonNull("url")) urls.add(document.get("url").asString().split("#", 2)[0]);
      String publisher = document.path("publisherType").asString("UNKNOWN");
      publishers.add(publisher);
      boolean canConfirmEnd = official ? publisher.equals("GOVERNMENT") : INSTITUTIONS.contains(publisher) || exception;
      if (until != null && canConfirmEnd
          && !OffsetDateTime.parse(source.get("checkedAt").asString()).toInstant().isBefore(until))
        reviewedAfterEnd = true;
    }
    if (official) {
      if (!publishers.contains("GOVERNMENT"))
        add(errors, path + "/sources", "OFFICIAL_SOURCE_REQUIRED", "공식 여행경보는 발령 기관의 원문을 대조해 주세요.");
    } else if (Collections.disjoint(publishers, INSTITUTIONS) && !exception) {
      add(errors, path + "/exceptionReason", "EXCEPTION_REASON_REQUIRED", "비공식·미분류 자료를 게시하려면 검토 사유를 입력해 주세요.");
    }
    if ("CONFLICT".equals(status)) {
      if (urls.size() < 2)
        add(errors, path + "/sources", "CONFLICT_SOURCES_REQUIRED", "상충하는 원문을 두 곳 이상 대조해 주세요.");
      if (!item.hasNonNull("conflictSummary"))
        add(errors, path + "/conflictSummary", "CONFLICT_SUMMARY_REQUIRED", "출처별로 어떤 내용이 다른지 입력해 주세요.");
    } else if (item.hasNonNull("conflictSummary")) {
      add(errors, path + "/conflictSummary", "CONFLICT_STATUS_REQUIRED", "공개 상충 요약은 자료 상충 상태에서만 사용해요.");
    }
    if ("ENDED".equals(status) && !reviewedAfterEnd)
      add(errors, path + "/effectiveUntil", "END_REVIEW_REQUIRED", "예정 기간이 지난 뒤 원문을 대조하고 종료를 승인해 주세요.");
  }

  /**
   * 검증을 중단하지 않고 항목별 위반 사유를 누적함.
   *
   * @param errors 발견한 위반 항목을 추가할 목록
   * @param path 위반한 입력을 가리키는 JSON Pointer
   * @param code 호출자가 오류 원인을 구분하는 서비스 코드
   * @param message 관리자에게 제공할 오류 설명
   */
  private static void add(List<Violation> errors, String path, String code, String message) {
    errors.add(new Violation(path, code, message));
  }

}
