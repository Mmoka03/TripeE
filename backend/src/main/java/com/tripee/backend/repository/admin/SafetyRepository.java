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
  private final String currentSql;

  public SafetyRepository(JdbcClient jdbc, ObjectMapper json,
      @Value("classpath:sql/safety-current.sql") Resource sql) throws IOException {
    this.jdbc = jdbc;
    this.json = json;
    this.currentSql = sql.getContentAsString(StandardCharsets.UTF_8);
  }

  public Optional<JsonNode> current(long cityId) {
    return jdbc.sql(currentSql).param("city", cityId)
        .query((row, n) -> json.readTree(row.getString("result"))).optional();
  }
}
