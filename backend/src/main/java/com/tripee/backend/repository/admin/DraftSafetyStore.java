package com.tripee.backend.repository.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.SafetyEvidence;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 안전정보 버전과 출처 변경을 기존 도시 트랜잭션 안에서 처리함. */
@Repository
@Profile("postgres")
class DraftSafetyStore {
  private final JdbcClient jdbc;
  private final ObjectMapper json;
  private final DraftSourceStore sourceStore;

  DraftSafetyStore(JdbcClient jdbc, ObjectMapper json, DraftSourceStore sourceStore) {
    this.sourceStore = sourceStore;
    this.jdbc = jdbc;
    this.json = json;
  }

  /** 안전 초안을 처음 만들 때 기준 게시본이 바뀌었으면 충돌을 알리고 기존 초안은 같은 리비전에서 항목을 교체함. */
  void replaceSafety(long cityId, long revision, long actorId, JsonNode input) {
    SafetyPointers state = jdbc.sql("""
        SELECT c.published_safety_revision_id, r.base_safety_revision_id, r.draft_safety_revision_id
        FROM city c JOIN city_revision r ON r.id=c.draft_revision_id WHERE c.id=:city
        """).param("city", cityId).query((r, n) -> new SafetyPointers(
            r.getObject("published_safety_revision_id", Long.class), r.getObject("base_safety_revision_id", Long.class),
            r.getObject("draft_safety_revision_id", Long.class))).single();
    if (state.draft() == null && !java.util.Objects.equals(state.base(), state.published())) {
      throw ApiException.safetyChanged(java.util.Objects.toString(state.base(), null),
          java.util.Objects.toString(state.published(), null), java.util.List.of());
    }
    Long previousRevision = state.draft() == null ? state.published() : state.draft();
    List<SafetyInput> items = prepareSafety(previousRevision, input);
    long safetyId;
    if (state.draft() == null) {
      safetyId = jdbc.sql("""
          INSERT INTO safety_revision(city_id, base_revision_id, review_state, created_by)
          VALUES (:city, :base, :state, :actor) RETURNING id
          """).param("city", cityId).param("base", state.base(), java.sql.Types.BIGINT)
          .param("state", input.get("reviewState").asString()).param("actor", actorId).query(Long.class).single();
      jdbc.sql("UPDATE city_revision SET draft_safety_revision_id=:safety WHERE id=:revision")
          .param("safety", safetyId).param("revision", revision).update();
    } else {
      safetyId = state.draft();
      jdbc.sql("UPDATE safety_revision SET review_state=:state WHERE id=:id AND published_at IS NULL")
          .param("state", input.get("reviewState").asString()).param("id", safetyId).update();
      jdbc.sql("DELETE FROM safety_item WHERE safety_revision_id=:id").param("id", safetyId).update();
    }
    insertSafetyItems(safetyId, actorId, items);
  }

  /** 항목별 출처의 존재 여부를 검사하고 이전 근거와 대조해 유지할 검수 기록을 결정함. */
  private java.util.List<SafetyInput> prepareSafety(Long previousRevision, JsonNode input) {
    ArrayList<SafetyInput> items = new ArrayList<>();
    Set<Long> existing = sourceStore.existingIds(input.get("items"));
    Map<SafetyEvidence, Check> previous = previousChecks(previousRevision);
    for (int i = 0; i < input.get("items").size(); i++) {
      JsonNode item = input.get("items").get(i);
      ArrayList<DraftSourceStore.Link> sources = new ArrayList<>();
      for (int j = 0; j < item.get("sources").size(); j++) {
        JsonNode source = item.get("sources").get(j);
        SafetyEvidence evidence = SafetyEvidence.from(item, source);
        if (!existing.contains(evidence.sourceId())) {
          throw invalid("/items/" + i + "/sources/" + j + "/sourceDocumentId", "안전정보 출처를 확인해 주세요.");
        }
        Check prior = previous.get(evidence);
        if ("RECHECKING".equals(evidence.status()) && previous.containsKey(evidence.asActive())) {
          prior = prior == null ? previous.get(evidence.asActive()) : Check.NONE;
        }
        if (prior == null) prior = Check.NONE;
        sources.add(new DraftSourceStore.Link(evidence.sourceId(), evidence.note(), evidence.excerpt(),
            source.get("reviewAction").asString().equals("CONFIRM"), prior.at(), prior.by()));
      }
      items.add(new SafetyInput(item, sources));
    }
    return items;
  }

  /** 새 안전 리비전을 게시하고 도시가 참조하는 안전 게시본 ID를 갱신함. */
  long createPublishedSafety(long cityId, long actorId, Long previousRevision, JsonNode input) {
    long safetyId = insertPublishedRevision(cityId, null, actorId, previousRevision, input);
    jdbc.sql("UPDATE city SET published_safety_revision_id=:safety WHERE id=:city")
        .param("safety", safetyId).param("city", cityId).update();
    return safetyId;
  }

  /** 도시의 안전 게시본 참조를 변경하지 않고 국가에 속한 안전 리비전을 게시함. */
  long createPublishedCountrySafety(long countryId, long actorId, Long previousRevision, JsonNode input) {
    return insertPublishedRevision(null, countryId, actorId, previousRevision, input);
  }

  /** 이전 리비전을 기준으로 새 게시자와 게시 시각을 기록하고 안전 항목 및 출처를 연결함. */
  private long insertPublishedRevision(Long cityId, Long countryId, long actorId, Long previousRevision, JsonNode input) {
    List<SafetyInput> items = prepareSafety(previousRevision, input);
    long safetyId = jdbc.sql("""
        INSERT INTO safety_revision(city_id,country_id,base_revision_id,review_state,created_by,published_by,published_at)
        VALUES (:city,:country,:base,:state,:actor,:actor,CURRENT_TIMESTAMP) RETURNING id
        """).param("city", cityId, java.sql.Types.BIGINT).param("country", countryId, java.sql.Types.BIGINT)
        .param("base", previousRevision, java.sql.Types.BIGINT)
        .param("state", input.get("reviewState").asString()).param("actor", actorId).query(Long.class).single();
    insertSafetyItems(safetyId, actorId, items);
    return safetyId;
  }

  /** 안전정보 독립 게시 전후 내용을 당시 도시 게시본 ID 및 새 안전 리비전 ID와 함께 기록함. */
  void auditSafety(long cityId, long actorId, long safetyId, JsonNode before, JsonNode after) {
    jdbc.sql("""
        INSERT INTO audit_event(actor_id,city_ref_id,revision_ref_id,safety_revision_ref_id,action,before_data,after_data)
        VALUES (:actor,:city,(SELECT published_revision_id FROM city WHERE id=:city),:safety,
                'SAFETY_PUBLISH',CAST(:before AS jsonb),CAST(:after AS jsonb))
        """).param("actor", actorId).param("city", cityId).param("safety", safetyId)
        .param("before", json.writeValueAsString(before)).param("after", json.writeValueAsString(after)).update();
  }

  /** 적용 범위와 유효 기간, 신뢰 상태를 항목별로 저장하고 생성된 ID에 검수 출처를 연결함. */
  private void insertSafetyItems(long safetyId, long actorId, java.util.List<SafetyInput> items) {
    for (SafetyInput entry : items) {
      JsonNode item = entry.item();
      long id = jdbc.sql("""
          INSERT INTO safety_item(safety_revision_id,kind,assessment,official_level,scope_type,original_scope_text,
            city_coverage,city_scope_note,title,body,display_order,effective_from,effective_until,
            reliability_status,conflict_summary,exception_reason)
          VALUES (:revision,:kind,:assessment,:level,:scope,:original,:coverage,:scopeNote,:title,:body,:position,
            CAST(:effectiveFrom AS timestamptz),CAST(:effectiveUntil AS timestamptz),:status,:conflict,:reason) RETURNING id
          """).param("revision", safetyId).param("kind", item.get("kind").asString())
          .param("assessment", item.get("assessment").asString())
          .param("level", nullable(item.get("officialLevel")), java.sql.Types.VARCHAR)
          .param("scope", nullable(item.get("scopeType")), java.sql.Types.VARCHAR)
          .param("original", nullable(item.get("originalScopeText")), java.sql.Types.VARCHAR)
          .param("coverage", nullable(item.get("cityCoverage")), java.sql.Types.VARCHAR)
          .param("scopeNote", nullable(item.get("cityScopeNote")), java.sql.Types.VARCHAR)
          .param("title", nullable(item.get("title")), java.sql.Types.VARCHAR)
          .param("body", nullable(item.get("body")), java.sql.Types.VARCHAR)
          .param("position", item.get("displayOrder").asInt())
          .param("effectiveFrom", nullable(item.get("effectiveFrom")), java.sql.Types.VARCHAR)
          .param("effectiveUntil", nullable(item.get("effectiveUntil")), java.sql.Types.VARCHAR)
          .param("status", status(item)).param("conflict", nullable(item.get("conflictSummary")), java.sql.Types.VARCHAR)
          .param("reason", nullable(item.get("exceptionReason")), java.sql.Types.VARCHAR)
          .query(Long.class).single();
      sourceStore.insertSafety(id, actorId, entry.sources());
    }
  }

  /** 이전 리비전의 내용과 근거를 기준으로 검수 기록을 찾되 중복되어 대상을 특정할 수 없는 기록은 제외함. */
  private Map<SafetyEvidence, Check> previousChecks(Long revision) {
    if (revision == null) return Map.of();
    HashMap<SafetyEvidence, Check> result = new HashMap<>();
    jdbc.sql("""
        SELECT i.kind, i.assessment, i.official_level, i.scope_type, i.original_scope_text,
               i.city_coverage, i.city_scope_note, i.title, i.body, i.effective_from, i.effective_until,
               i.reliability_status, i.conflict_summary, i.exception_reason,
               s.source_document_id, s.evidence_note, s.evidence_excerpt, s.checked_at, s.checked_by
        FROM safety_item i JOIN safety_source s ON s.safety_item_id=i.id
        WHERE i.safety_revision_id=:revision
        """).param("revision", revision).query(row -> {
          var key = new SafetyEvidence(row.getString("kind"), row.getString("assessment"),
              row.getString("official_level"), row.getString("scope_type"), row.getString("original_scope_text"),
              row.getString("city_coverage"), row.getString("city_scope_note"), row.getString("title"),
              row.getString("body"), instant(row.getObject("effective_from", OffsetDateTime.class)),
              instant(row.getObject("effective_until", OffsetDateTime.class)),
              row.getLong("source_document_id"), row.getString("evidence_note"), row.getString("evidence_excerpt"),
              row.getString("reliability_status"), row.getString("conflict_summary"), row.getString("exception_reason"));
          OffsetDateTime checked = row.getObject("checked_at", OffsetDateTime.class);
          Check check = checked == null ? Check.NONE : new Check(checked.toString(), row.getLong("checked_by"));
          // 이전 중복 중 한 건만 확인됐어도 일대일 대응을 확정할 수 없다.
          result.merge(key, check, (left, right) -> Check.NONE);
        });
    return result;
  }

  private static Instant instant(OffsetDateTime value) { return value == null ? null : value.toInstant(); }

  /** 이전 출처의 검수 시각과 검수자를 묶고 승계할 기록이 없으면 두 값을 모두 비워 표현함. */
  private record Check(String at, Long by) {
    static final Check NONE = new Check(null, null);
  }

  /** 안전 초안의 기준 버전과 현재 게시본을 대조할 수 있도록 세 리비전 ID를 구분함. */
  private record SafetyPointers(Long published, Long base, Long draft) {}
  /** 저장할 안전 항목과 출처별 검수 정보를 한 쌍으로 전달함. */
  private record SafetyInput(JsonNode item, java.util.List<DraftSourceStore.Link> sources) {}

  private static String status(JsonNode item) { return item.path("reliabilityStatus").asString("ACTIVE"); }
  private static String nullable(JsonNode value) { return value == null || value.isNull() ? null : value.asString(); }
  private static ApiException invalid(String path, String message) {
    return ApiException.validation(path, message);
  }
}
