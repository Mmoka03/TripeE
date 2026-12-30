package com.tripee.backend.repository.admin;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 호출자의 도시 트랜잭션에서 출처를 일괄 조회하고 항목별로 연결을 저장한다. */
@Repository
@Profile("postgres")
class DraftSourceStore {
  private final JdbcClient jdbc;
  private final ObjectMapper json;

  /**
   * 일반 콘텐츠와 안전정보의 출처를 한 번에 처리할 수 있도록 구성함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param json 문서 ID와 연결 정보를 SQL에 전달할 JSON 배열로 변환하는 매퍼
   */
  DraftSourceStore(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * 요청 항목의 출처 ID를 중복 없이 모아 실제로 등록된 문서의 ID만 반환함.
   *
   * @param items 각 항목에 출처 배열이 포함된 일반 콘텐츠 또는 안전정보 목록
   * @return 등록된 문서 ID 집합. 요청에 출처가 없으면 빈 집합
   */
  Set<Long> existingIds(JsonNode items) {
    HashSet<Long> requested = new HashSet<>();
    for (JsonNode item : items) {
      for (JsonNode source : item.get("sources")) {
        requested.add(Long.parseLong(source.get("sourceDocumentId").asString()));
      }
    }
    // 출처 없는 초안은 저장할 수 있으므로 빈 ID 집합으로 DB 조회를 생략함.
    if (requested.isEmpty()) return Set.of();
    return Set.copyOf(jdbc.sql("""
        SELECT id FROM source_document
        WHERE id IN (SELECT value::bigint FROM jsonb_array_elements_text(CAST(:ids AS jsonb)))
        """).param("ids", json.writeValueAsString(requested)).query(Long.class).list());
  }

  /**
   * 출처별 근거와 재확인 여부, 유지할 기존 검수 시각과 검수자를 함께 전달함.
   *
   * @param id 연결할 출처 문서 ID
   * @param note 주장의 근거를 기록한 검수 메모
   * @param excerpt 안전정보의 원문 발췌. 일반 콘텐츠이면 {@code null}
   * @param confirm 기존 기록과 무관하게 현재 관리자가 다시 확인하면 참
   * @param checkedAt 재확인하지 않을 때 유지할 이전 검수 시각. 기록이 없으면 {@code null}
   * @param checkedBy 유지할 이전 검수자 ID. 확인 기록이 없으면 {@code null}
   */
  record Link(long id, String note, String excerpt, boolean confirm, String checkedAt, Long checkedBy) {}

  // checkedAt과 checkedBy에는 서버가 찾은 기존 기록만 전달된다.
  private static final String VALUES = """
      SELECT :item, e.id, e.note, CASE WHEN e.confirm THEN CURRENT_TIMESTAMP ELSE e."checkedAt" END,
             CASE WHEN e.confirm THEN :actor ELSE e."checkedBy" END%s
      FROM jsonb_to_recordset(CAST(:links AS jsonb)) AS e(
        id bigint, note text, excerpt text, confirm boolean, "checkedAt" timestamptz, "checkedBy" bigint)
      """;

  /**
   * 콘텐츠 출처를 연결하고 확인 요청이 있으면 현재 관리자와 트랜잭션 시각을 기록함.
   *
   * @param item 일반 콘텐츠 항목 ID
   * @param actor 이번에 근거를 확인한 관리자 ID
   * @param links 항목에 연결할 출처 목록. 비어 있으면 저장을 생략함
   */
  void insertContent(long item, long actor, List<Link> links) {
    insert("""
        INSERT INTO content_source(content_item_id,source_document_id,evidence_note,checked_at,checked_by)
        """ + VALUES.formatted(""), item, actor, links);
  }

  /**
   * 안전정보의 출처와 검수 정보에 근거로 사용한 원문 발췌를 함께 저장함.
   *
   * @param item 안전정보 항목 ID
   * @param actor 이번에 근거를 확인한 관리자 ID
   * @param links 항목에 연결할 출처 목록. 비어 있으면 저장을 생략함
   */
  void insertSafety(long item, long actor, List<Link> links) {
    insert("""
        INSERT INTO safety_source(safety_item_id,source_document_id,evidence_note,checked_at,checked_by,evidence_excerpt)
        """ + VALUES.formatted(", e.excerpt"), item, actor, links);
  }

  /**
   * 항목에 연결할 출처가 있을 때만 JSON 배열을 전달해 한 번에 저장함.
   *
   * @param sql 항목 종류별로 선택한 출처 일괄 등록문
   * @param item 출처를 연결할 항목 ID
   * @param actor 이번에 근거를 확인한 관리자 ID
   * @param links 항목에 연결할 출처 목록. 비어 있으면 저장을 생략함
   */
  private void insert(String sql, long item, long actor, List<Link> links) {
    if (links.isEmpty()) return;
    jdbc.sql(sql).param("item", item).param("actor", actor)
        .param("links", json.writeValueAsString(links)).update();
  }
}
