package com.tripee.backend.model.admin;

import java.time.Instant;
import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;

/**
 * 중복 검사와 이전 확인 기록 조회가 공유하는 근거 식별 기준. 순서와 확인 동작은 제외한다.
 *
 * @param kind 공식 여행경보 또는 현지 주의사항 유형
 * @param assessment 발령 여부 또는 현지 주의 판정
 * @param level 공식 경보 단계. 적용되지 않으면 {@code null}
 * @param scope 원문이 지칭하는 지역 범위의 유형
 * @param original 출처에 기재된 원래 대상 지역 문구
 * @param coverage 도시 전체 또는 일부에 해당하는지 나타내는 범위
 * @param cityNote 해당 도시에 적용되는 범위에 대한 설명
 * @param title 검토한 안전 항목의 제목
 * @param body 근거와 대조한 본문
 * @param from 효력 시작 시각. 미지정 시 {@code null}
 * @param until 효력 종료 시각. 미지정 시 {@code null}
 * @param sourceId 해당 항목과 연결한 출처 문서 ID
 * @param note 관리자가 확인한 근거 메모
 * @param excerpt 출처에서 근거로 발췌한 문구
 * @param status 재확인 여부 등을 구분하는 자료 신뢰 상태
 * @param conflict 상충하는 출처별 내용의 차이
 * @param reason 예외적으로 자료 사용을 승인한 이유
 */
public record SafetyEvidence(String kind, String assessment, String level, String scope, String original,
                             String coverage, String cityNote, String title, String body, Instant from,
                             Instant until, long sourceId, String note, String excerpt,
                             String status, String conflict, String reason) {
  /**
   * 안전정보 항목과 연결된 출처를 하나의 비교 키로 만들고 유효 기간을 절대 시각으로 맞춤.
   *
   * @param item 종류·유효 시각·신뢰 상태를 포함한 안전 항목
   * @param link 비교할 출처 ID와 근거 메모를 가진 연결 정보
   * @return 표시 순서와 검토 동작을 제외한 항목·출처 조합
   */
  public static SafetyEvidence from(JsonNode item, JsonNode link) {
    // 같은 근거를 여러 순서로 제출해도 검출하도록 표시 순서와 KEEP·CONFIRM 선택은 비교에서 제외함.
    return new SafetyEvidence(text(item, "kind"), text(item, "assessment"), text(item, "officialLevel"),
        text(item, "scopeType"), text(item, "originalScopeText"), text(item, "cityCoverage"),
        text(item, "cityScopeNote"), text(item, "title"), text(item, "body"),
        instant(item.get("effectiveFrom")), instant(item.get("effectiveUntil")),
        Long.parseLong(link.get("sourceDocumentId").asString()), text(link, "evidenceNote"),
        text(link, "evidenceExcerpt"), item.path("reliabilityStatus").asString("ACTIVE"),
        text(item, "conflictSummary"), text(item, "exceptionReason"));
  }

  /**
   * 나머지 근거는 유지한 채 신뢰 상태만 활성으로 바꿔 이전 확인 기록과 비교할 수 있게 함.
   *
   * @return 활성 상태의 기존 공개 근거를 찾기 위한 비교용 복사본
   */
  public SafetyEvidence asActive() {
    return new SafetyEvidence(kind, assessment, level, scope, original, coverage, cityNote, title, body,
        from, until, sourceId, note, excerpt, "ACTIVE", conflict, reason);
  }

  /**
   * 공개본과 입력 본문에서 선택 항목이 생략되는 방식을 통일함.
   *
   * @param item 출처 또는 안전 항목의 JSON 객체
   * @param field 비교에 사용할 문자열 필드명
   * @return 필드값. 누락과 명시적 {@code null}은 모두 {@code null}
   */
  private static String text(JsonNode item, String field) {
    JsonNode value = item.get(field);
    return value == null || value.isNull() ? null : value.asString();
  }

  /**
   * 서로 다른 시간대 표기로 인한 중복 근거 판정 오류를 방지함.
   *
   * @param value 시간대가 포함된 시각 문자열을 담은 JSON 값
   * @return 같은 순간을 같은 값으로 비교할 수 있는 절대 시각. 값이 없으면 {@code null}
   */
  private static Instant instant(JsonNode value) {
    return value == null || value.isNull() ? null : OffsetDateTime.parse(value.asString()).toInstant();
  }
}
