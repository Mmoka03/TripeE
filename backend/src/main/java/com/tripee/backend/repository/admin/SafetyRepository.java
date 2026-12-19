package com.tripee.backend.repository.admin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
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

  private final String adminFields;
  private final String countryFields;

  public SafetyRepository(JdbcClient jdbc, ObjectMapper json,
      @Value("classpath:sql/safety-current.sql") Resource sql) throws IOException {
    this.jdbc = jdbc;
    this.json = json;
    this.adminFields = sql.getContentAsString(StandardCharsets.UTF_8);
    this.countryFields = adminFields + " || jsonb_build_object('baseRevisionId', sr.base_revision_id::text)";
  }

  public Optional<JsonNode> current(long cityId) {
    return read(jdbc.sql("SELECT " + adminFields + """
        FROM city c LEFT JOIN safety_revision sr ON sr.id=c.published_safety_revision_id
        LEFT JOIN admin_account a ON a.id=sr.published_by WHERE c.id=:city
        """).param("city", cityId));
  }

  public Optional<Long> lockCountry(String code) {
    return jdbc.sql("SELECT id FROM country WHERE code=:code FOR UPDATE")
        .param("code", code).query(Long.class).optional();
  }

  public Optional<JsonNode> currentForCountry(String code) {
    return read(jdbc.sql("SELECT " + countryFields + """
         FROM country c LEFT JOIN LATERAL (
           SELECT * FROM safety_revision WHERE country_id=c.id AND published_at IS NOT NULL ORDER BY id DESC LIMIT 1
         ) sr ON true LEFT JOIN admin_account a ON a.id=sr.published_by WHERE c.code=:code
        """).param("code", code));
  }

  public Optional<JsonNode> countryRevision(String code, long revisionId) {
    return read(jdbc.sql("SELECT " + countryFields + """
         FROM safety_revision sr JOIN country c ON c.id=sr.country_id
         JOIN admin_account a ON a.id=sr.published_by
         WHERE c.code=:code AND sr.id=:revision AND sr.published_at IS NOT NULL
        """).param("code", code).param("revision", revisionId));
  }

  private Optional<JsonNode> read(JdbcClient.StatementSpec statement) {
    return statement.query((r,n) -> json.readTree(r.getString(1))).optional();
  }
}
