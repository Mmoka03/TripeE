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

  /**
   * 안전정보 항목의 출처와 검수 기록을 버전별로 연결하도록 구성함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param json 조회한 JSON을 읽거나 감사 기록을 직렬화할 매퍼
   * @param sourceStore 출처 문서 확인과 검수 이력 연결을 담당하는 저장소
   */
  DraftSafetyStore(JdbcClient jdbc, ObjectMapper json, DraftSourceStore sourceStore) {
    this.sourceStore = sourceStore;
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * 안전정보를 처음 저장할 때 기준 공개본이 바뀌었다면 오래된 내용이 저장되지 않도록 재검토를 요청함.
   * 이미 작성한 안전 초안은 계속 저장할 수 있지만 기존 검토 기준을 유지해 충돌 시 재검토를 거치도록 함.
   *
   * @param cityId 대상 도시 ID
   * @param revision 교체할 일반 초안의 리비전 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param input 일반 초안 또는 재검토 요청에서 추출한 안전정보 본문
   * @throws ApiException 처음 편집할 기준 게시본이 바뀌었거나 출처가 존재하지 않는 경우
   * @see "docs/backend/api-v1.md §6 초안 저장 계약"
   */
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
    // 첫 저장은 공개본의 근거와 비교하고 이후 저장은 가장 최근에 편집한 초안과 비교함.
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

  /**
   * 항목별 출처의 존재 여부를 검사하고 이전 근거와 대조해 유지할 검수 기록을 결정함.
   *
   * @param previousRevision 직전 안전정보 리비전 ID. 비교할 버전이 없으면 {@code null}
   * @param input 검토 상태와 출처가 포함된 안전정보 전체
   * @return 기존 확인 기록의 유지 여부를 판정한 항목별 입력과 출처 목록
   * @throws ApiException 연결할 출처 문서가 등록되어 있지 않은 경우
   */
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
        // 활성 상태의 확인도 유지할 수 있지만 재확인 중인 동일 근거까지 존재하면 어느 기록인지 확정할 수 없음.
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

  /**
   * 새 안전 리비전을 게시하고 도시가 참조하는 안전 게시본 ID를 갱신함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param previousRevision 직전 안전정보 리비전 ID. 비교할 버전이 없으면 {@code null}
   * @param input 검토 상태와 출처를 포함한 게시용 안전정보
   * @return 게시 시각과 게시자를 기록한 새 안전정보 리비전 ID
   * @throws ApiException 등록되지 않은 출처를 참조한 경우
   */
  long createPublishedSafety(long cityId, long actorId, Long previousRevision, JsonNode input) {
    long safetyId = insertPublishedRevision(cityId, null, actorId, previousRevision, input);
    jdbc.sql("UPDATE city SET published_safety_revision_id=:safety WHERE id=:city")
        .param("safety", safetyId).param("city", cityId).update();
    return safetyId;
  }

  /**
   * 도시의 안전 게시본 참조를 변경하지 않고 국가에 속한 안전 리비전을 게시함.
   *
   * @param countryId 전국 공지를 게시할 국가 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param previousRevision 직전 안전정보 리비전 ID. 비교할 버전이 없으면 {@code null}
   * @param input 검토 상태와 출처를 포함한 게시용 안전정보
   * @return 게시 시각과 게시자를 기록한 새 안전정보 리비전 ID
   * @throws ApiException 등록되지 않은 출처를 참조한 경우
   */
  long createPublishedCountrySafety(long countryId, long actorId, Long previousRevision, JsonNode input) {
    return insertPublishedRevision(null, countryId, actorId, previousRevision, input);
  }

  /**
   * 이전 리비전을 기준으로 새 게시자와 게시 시각을 기록하고 안전 항목 및 출처를 연결함.
   *
   * @param cityId 대상 도시 ID. 국가 공지이면 {@code null}
   * @param countryId 대상 국가 ID. 도시 정보이면 {@code null}
   * @param actorId 작업을 수행한 관리자 ID
   * @param previousRevision 직전 안전정보 리비전 ID. 비교할 버전이 없으면 {@code null}
   * @param input 검토 상태와 출처를 포함한 게시용 안전정보
   * @return 게시 시각과 게시자를 기록한 새 안전정보 리비전 ID
   * @throws ApiException 등록되지 않은 출처를 참조한 경우
   */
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

  /**
   * 안전정보 독립 게시 전후 내용을 당시 도시 게시본 ID 및 새 안전 리비전 ID와 함께 기록함.
   *
   * @param cityId 대상 도시 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param safetyId 새로 게시한 안전정보 리비전 ID
   * @param before 독립 게시 직전의 공개 안전정보
   * @param after 새 버전으로 전환한 뒤 조회한 공개 안전정보
   */
  void auditSafety(long cityId, long actorId, long safetyId, JsonNode before, JsonNode after) {
    jdbc.sql("""
        INSERT INTO audit_event(actor_id,city_ref_id,revision_ref_id,safety_revision_ref_id,action,before_data,after_data)
        VALUES (:actor,:city,(SELECT published_revision_id FROM city WHERE id=:city),:safety,
                'SAFETY_PUBLISH',CAST(:before AS jsonb),CAST(:after AS jsonb))
        """).param("actor", actorId).param("city", cityId).param("safety", safetyId)
        .param("before", json.writeValueAsString(before)).param("after", json.writeValueAsString(after)).update();
  }

  /**
   * 적용 범위와 유효 기간, 신뢰 상태를 항목별로 저장하고 생성된 ID에 검수 출처를 연결함.
   *
   * @param safetyId 항목을 저장할 안전 초안 또는 게시본 ID
   * @param actorId 작업을 수행한 관리자 ID
   * @param items 출처를 확인하고 이전 검수 기록과 대조한 항목 목록
   */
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

  /**
   * 이전 리비전의 내용과 근거를 기준으로 검수 기록을 찾되 중복되어 대상을 특정할 수 없는 기록은 제외함.
   *
   * @param revision 기존 안전 초안 또는 게시본 ID. 비교할 대상이 없으면 {@code null}
   * @return 근거별 검수 기록. 중복 또는 미검수 근거는 {@code Check.NONE}으로 표시함
   */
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
          // 검수 시각이 없는 근거에 검수자만 남지 않도록 두 값을 함께 비움.
          Check check = checked == null ? Check.NONE : new Check(checked.toString(), row.getLong("checked_by"));
          // 이전 중복 중 한 건만 확인됐어도 일대일 대응을 확정할 수 없다.
          result.merge(key, check, (left, right) -> Check.NONE);
        });
    return result;
  }

  /**
   * 같은 유효 시각을 서로 다른 오프셋으로 입력해도 같은 근거로 비교함.
   *
   * @param value 시간대 오프셋을 포함한 효력 시작·종료 시각
   * @return 시간대에 무관하게 비교할 시각. 값이 없으면 {@code null}
   */
  private static Instant instant(OffsetDateTime value) { return value == null ? null : value.toInstant(); }

  /**
   * 이전 출처의 검수 시각과 검수자를 묶고 승계할 기록이 없으면 두 값을 모두 비워 표현함.
   *
   * @param at 기존 출처 확인 시각 문자열. 유지할 기록이 없으면 {@code null}
   * @param by 확인한 관리자 ID. 유지할 기록이 없으면 {@code null}
   */
  private record Check(String at, Long by) {
    /** 이전에 확인하지 않았거나 근거가 중복되어 검수 기록을 승계할 수 없는 상태임. */
    static final Check NONE = new Check(null, null);
  }

  /**
   * 안전 초안의 기준 버전과 현재 게시본을 대조할 수 있도록 세 리비전 ID를 구분함.
   *
   * @param published 현재 안전 게시본 ID. 미게시 시 {@code null}
   * @param base 일반 초안에서 마지막으로 검토한 안전 게시본 ID. 기준이 없으면 {@code null}
   * @param draft 수정 중인 안전 초안 ID. 최초 편집 전에는 {@code null}
   */
  private record SafetyPointers(Long published, Long base, Long draft) {}
  /**
   * 저장할 안전 항목과 출처별 검수 정보를 한 쌍으로 전달함.
   *
   * @param item 입력한 안전정보 한 항목
   * @param sources 해당 항목에 연결할 출처와 검수 상태 목록
   */
  private record SafetyInput(JsonNode item, java.util.List<DraftSourceStore.Link> sources) {}

  /**
   * 신뢰 상태를 명시하지 않은 기존 요청도 활성 상태로 저장함.
   *
   * @param item 신뢰 상태를 추출할 안전정보 한 항목
   * @return 입력한 신뢰 상태. 생략 시 {@code ACTIVE}
   */
  private static String status(JsonNode item) { return item.path("reliabilityStatus").asString("ACTIVE"); }
  /**
   * 선택 항목의 JSON 값을 JDBC에 바인딩할 문자열로 변환함.
   *
   * @param value 선택 항목의 JSON 노드. 생략한 필드는 {@code null}
   * @return 문자열 값. 필드 누락과 JSON의 null은 Java의 {@code null}
   */
  private static String nullable(JsonNode value) { return value == null || value.isNull() ? null : value.asString(); }
  /**
   * 저장할 수 없는 참조를 요청 본문의 정확한 위치와 연결함.
   *
   * @param path 잘못된 값을 가리키는 요청 본문의 JSON Pointer
   * @param message 관리자에게 전달할 검증 실패 사유
   * @return 위반 경로와 메시지를 담은 422 검증 오류
   */
  private static ApiException invalid(String path, String message) {
    return ApiException.validation(path, message);
  }
}
