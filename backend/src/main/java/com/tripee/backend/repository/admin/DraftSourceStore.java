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

  DraftSourceStore(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  Set<Long> existingIds(JsonNode items) {
    HashSet<Long> requested = new HashSet<>();
    for (JsonNode item : items) {
      for (JsonNode source : item.get("sources")) {
        requested.add(Long.parseLong(source.get("sourceDocumentId").asString()));
      }
    }
    if (requested.isEmpty()) return Set.of();
    return Set.copyOf(jdbc.sql("""
        SELECT id FROM source_document
        WHERE id IN (SELECT value::bigint FROM jsonb_array_elements_text(CAST(:ids AS jsonb)))
        """).param("ids", json.writeValueAsString(requested)).query(Long.class).list());
  }

  record Link(long id, String note, String excerpt, boolean confirm, String checkedAt, Long checkedBy) {}

  // checkedAt과 checkedBy에는 서버가 찾은 기존 기록만 전달된다.
  private static final String VALUES = """
      SELECT :item, e.id, e.note, CASE WHEN e.confirm THEN CURRENT_TIMESTAMP ELSE e."checkedAt" END,
             CASE WHEN e.confirm THEN :actor ELSE e."checkedBy" END%s
      FROM jsonb_to_recordset(CAST(:links AS jsonb)) AS e(
        id bigint, note text, excerpt text, confirm boolean, "checkedAt" timestamptz, "checkedBy" bigint)
      """;

  void insertContent(long item, long actor, List<Link> links) {
    insert("""
        INSERT INTO content_source(content_item_id,source_document_id,evidence_note,checked_at,checked_by)
        """ + VALUES.formatted(""), item, actor, links);
  }

  void insertSafety(long item, long actor, List<Link> links) {
    insert("""
        INSERT INTO safety_source(safety_item_id,source_document_id,evidence_note,checked_at,checked_by,evidence_excerpt)
        """ + VALUES.formatted(", e.excerpt"), item, actor, links);
  }

  private void insert(String sql, long item, long actor, List<Link> links) {
    if (links.isEmpty()) return;
    jdbc.sql(sql).param("item", item).param("actor", actor)
        .param("links", json.writeValueAsString(links)).update();
  }
}
