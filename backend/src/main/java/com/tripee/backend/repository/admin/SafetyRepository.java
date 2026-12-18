package com.tripee.backend.repository.admin;

import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Repository
@Profile("postgres")
public class SafetyRepository {
  private final JdbcClient jdbc;
  private final ObjectMapper json;

  public SafetyRepository(JdbcClient jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  private static final String ADMIN_FIELDS = """
        jsonb_build_object(
          'revisionId',sr.id::text,'reviewState',COALESCE(sr.review_state,'UNVERIFIED'),
          'publishedAt',sr.published_at,
          'publishedBy',CASE WHEN a.id IS NULL THEN NULL ELSE
            jsonb_build_object('id',a.id::text,'displayName',a.display_name) END,
          'items',COALESCE((SELECT jsonb_agg(jsonb_build_object(
            'id',i.id::text,'kind',i.kind,'assessment',i.assessment,'officialLevel',i.official_level,
            'scopeType',i.scope_type,'originalScopeText',i.original_scope_text,'cityCoverage',i.city_coverage,
            'cityScopeNote',i.city_scope_note,'title',i.title,'body',i.body,'displayOrder',i.display_order,
            'effectiveFrom',i.effective_from,'effectiveUntil',i.effective_until,
            'reliabilityStatus',i.reliability_status,'conflictSummary',i.conflict_summary,
            'exceptionReason',i.exception_reason,
            'sources',COALESCE((SELECT jsonb_agg(jsonb_build_object(
              'sourceDocument',jsonb_build_object('id',d.id::text,'url',d.url,'title',d.title,
                'publisher',d.publisher,'createdAt',d.created_at,'publisherType',d.publisher_type,
                'channel',d.channel,'sourcePublishedAt',d.source_published_at),
              'evidenceNote',ss.evidence_note,'evidenceExcerpt',ss.evidence_excerpt,'checkedAt',ss.checked_at,
              'checkedBy',CASE WHEN reviewer.id IS NULL THEN NULL ELSE
                jsonb_build_object('id',reviewer.id::text,'displayName',reviewer.display_name) END) ORDER BY d.id)
              FROM safety_source ss JOIN source_document d ON d.id=ss.source_document_id
              LEFT JOIN admin_account reviewer ON reviewer.id=ss.checked_by WHERE ss.safety_item_id=i.id),'[]'::jsonb))
            ORDER BY i.display_order) FROM safety_item i WHERE i.safety_revision_id=sr.id),'[]'::jsonb)
        )
        """;
  private static final String COUNTRY_FIELDS = ADMIN_FIELDS + " || jsonb_build_object('baseRevisionId', sr.base_revision_id::text)";

  public Optional<JsonNode> current(long cityId) {
    return read(jdbc.sql("SELECT " + ADMIN_FIELDS + """
        FROM city c LEFT JOIN safety_revision sr ON sr.id=c.published_safety_revision_id
        LEFT JOIN admin_account a ON a.id=sr.published_by WHERE c.id=:city
        """).param("city", cityId));
  }

  public Optional<Long> lockCountry(String code) {
    return jdbc.sql("SELECT id FROM country WHERE code=:code FOR UPDATE")
        .param("code", code).query(Long.class).optional();
  }

  public Optional<JsonNode> currentForCountry(String code) {
    return read(jdbc.sql("SELECT " + COUNTRY_FIELDS + """
         FROM country c LEFT JOIN LATERAL (
           SELECT * FROM safety_revision WHERE country_id=c.id AND published_at IS NOT NULL ORDER BY id DESC LIMIT 1
         ) sr ON true LEFT JOIN admin_account a ON a.id=sr.published_by WHERE c.code=:code
        """).param("code", code));
  }

  public Optional<JsonNode> countryRevision(String code, long revisionId) {
    return read(jdbc.sql("SELECT " + COUNTRY_FIELDS + """
         FROM safety_revision sr JOIN country c ON c.id=sr.country_id
         JOIN admin_account a ON a.id=sr.published_by
         WHERE c.code=:code AND sr.id=:revision AND sr.published_at IS NOT NULL
        """).param("code", code).param("revision", revisionId));
  }

  private Optional<JsonNode> read(JdbcClient.StatementSpec statement) {
    return statement.query((r,n) -> json.readTree(r.getString(1))).optional();
  }
}
