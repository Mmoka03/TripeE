package com.tripee.backend.repository.admin;

import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Profile("postgres")
public class SafetySourceCheckRepository {
  private final JdbcClient jdbc;

  public SafetySourceCheckRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public record Pending(String sourceDocumentId, String title, String url, String outcome,
                        OffsetDateTime checkedAt, String cityId, String cityName, String countryCode) {}

  public List<Pending> pending() {
    return jdbc.sql("""
        SELECT d.id, d.title, d.url, c.checked_at, s.city_id, s.country_code,
          CASE WHEN s.city_id IS NOT NULL THEN
            coalesce(p.name_ko,p.name_en,draft.name_ko,draft.name_en,'이름 미등록') END AS city_name,
          CASE WHEN bool_or(c.outcome='FAILED' AND c.checked_at >= s.human_checked_at) THEN 'FAILED'
               WHEN bool_or(c.changed_at > s.human_checked_at) THEN 'CHANGED' ELSE 'DUE' END AS reason
        FROM safety_source_check c JOIN safety_current_source s ON s.source_document_id=c.source_document_id
        JOIN source_document d ON d.id=c.source_document_id
        LEFT JOIN city target ON target.id=s.city_id
        LEFT JOIN city_revision p ON p.id=target.published_revision_id
        LEFT JOIN city_revision draft ON draft.id=target.draft_revision_id
        WHERE (c.outcome='FAILED' AND c.checked_at >= s.human_checked_at)
           OR c.changed_at > s.human_checked_at
           OR (c.outcome<>'FAILED' AND s.human_checked_at < s.effective_until AND c.checked_at >= s.effective_until)
        GROUP BY d.id,c.checked_at,s.city_id,s.country_code,p.id,draft.id ORDER BY c.checked_at DESC,d.id,s.city_id
        """).query((r,n) -> new Pending(r.getString("id"), r.getString("title"), r.getString("url"),
            r.getString("reason"), r.getObject("checked_at", OffsetDateTime.class),
            r.getString("city_id"), r.getString("city_name"), r.getString("country_code"))).list();
  }

  @Transactional
  public List<Long> claim(String url, OffsetDateTime slot) {
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:url, 0))")
        .param("url", url).query((r,n) -> true).single();
    return jdbc.sql("""
        INSERT INTO safety_source_check(source_document_id, slot_at)
        SELECT DISTINCT d.id, :slot FROM source_document d
        JOIN safety_current_source s ON s.source_document_id=d.id WHERE d.url=:url
        ON CONFLICT(source_document_id) DO UPDATE SET slot_at=EXCLUDED.slot_at
        WHERE safety_source_check.slot_at < EXCLUDED.slot_at
        RETURNING source_document_id
        """).param("url", url).param("slot", slot).query(Long.class).list();
  }

  public void record(List<Long> ids, OffsetDateTime slot, String digest) {
    jdbc.sql("""
        UPDATE safety_source_check SET checked_at=clock_timestamp(),
          outcome=CASE WHEN CAST(:digest AS text) IS NULL THEN 'FAILED' WHEN digest IS NULL THEN 'BASELINE'
                       WHEN digest=:digest THEN 'UNCHANGED' ELSE 'CHANGED' END,
          changed_at=CASE WHEN CAST(:digest AS text) IS NOT NULL AND digest IS NOT NULL AND digest<>:digest
                          THEN clock_timestamp() ELSE changed_at END,
          digest=coalesce(CAST(:digest AS text),digest)
        WHERE source_document_id IN (:ids) AND slot_at=:slot
        """).param("digest", digest, java.sql.Types.VARCHAR).param("ids", ids).param("slot", slot).update();
  }
}
