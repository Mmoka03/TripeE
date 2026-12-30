package com.tripee.backend.repository.city;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 도시 상세 SQL 한 번으로 공개 상태에 맞는 본문과 안전정보를 조회함. */
@Repository
@Profile("postgres")
public class CityDetailRepository {
  private final JdbcClient jdbc;
  private final ObjectMapper mapper;
  private final String query;

  public CityDetailRepository(JdbcClient jdbc, ObjectMapper mapper,
                       @Value("classpath:sql/city-detail.sql") Resource sql) throws IOException {
    this.jdbc = jdbc;
    this.mapper = mapper;
    this.query = sql.getContentAsString(StandardCharsets.UTF_8);
  }

  /** 준비 중인 도시는 요약과 안내 문구만 반환하고 비공개 도시는 조회 대상에서 제외함. */
  public Optional<JsonNode> find(long cityId) {
    return jdbc.sql(query).param("cityId", cityId)
        .query((row, n) -> mapper.readTree(row.getString("detail"))).optional();
  }


}
