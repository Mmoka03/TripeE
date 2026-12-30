package com.tripee.backend.model.admin;

import java.time.Instant;
import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;

/** 중복 검사와 이전 확인 기록 조회가 공유하는 근거 식별 기준. 순서와 확인 동작은 제외한다. */
public record SafetyEvidence(String kind, String assessment, String level, String scope, String original,
                             String coverage, String cityNote, String title, String body, Instant from,
                             Instant until, long sourceId, String note, String excerpt,
                             String status, String conflict, String reason) {
  /** 안전정보 항목과 연결된 출처를 하나의 비교 키로 만들고 유효 기간을 절대 시각으로 맞춤. */
  public static SafetyEvidence from(JsonNode item, JsonNode link) {
    return new SafetyEvidence(text(item, "kind"), text(item, "assessment"), text(item, "officialLevel"),
        text(item, "scopeType"), text(item, "originalScopeText"), text(item, "cityCoverage"),
        text(item, "cityScopeNote"), text(item, "title"), text(item, "body"),
        instant(item.get("effectiveFrom")), instant(item.get("effectiveUntil")),
        Long.parseLong(link.get("sourceDocumentId").asString()), text(link, "evidenceNote"),
        text(link, "evidenceExcerpt"), item.path("reliabilityStatus").asString("ACTIVE"),
        text(item, "conflictSummary"), text(item, "exceptionReason"));
  }

  /** 나머지 근거는 유지한 채 신뢰 상태만 활성으로 바꿔 이전 확인 기록과 비교할 수 있게 함. */
  public SafetyEvidence asActive() {
    return new SafetyEvidence(kind, assessment, level, scope, original, coverage, cityNote, title, body,
        from, until, sourceId, note, excerpt, "ACTIVE", conflict, reason);
  }

  private static String text(JsonNode item, String field) {
    JsonNode value = item.get(field);
    return value == null || value.isNull() ? null : value.asString();
  }

  private static Instant instant(JsonNode value) {
    return value == null || value.isNull() ? null : OffsetDateTime.parse(value.asString()).toInstant();
  }
}
