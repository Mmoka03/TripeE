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
  /** 외부 파일에서 한 번 읽은 쿼리에 요청마다 도시 ID를 바인딩함. */
  private final String query;

  /**
   * 공개 상세 응답을 구성할 SQL을 시작 시 한 번 읽어 둠.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param mapper DB가 조합한 상세 JSON을 읽을 매퍼
   * @param sql 공개 및 준비 중 도시를 구분하는 상세 조회 SQL 리소스
   * @throws IOException 도시 상세 SQL을 읽을 수 없는 경우
   */
  public CityDetailRepository(JdbcClient jdbc, ObjectMapper mapper,
                       @Value("classpath:sql/city-detail.sql") Resource sql) throws IOException {
    this.jdbc = jdbc;
    this.mapper = mapper;
    this.query = sql.getContentAsString(StandardCharsets.UTF_8);
  }

  /**
   * 준비 중인 도시는 요약과 안내 문구만 반환하고 비공개 도시는 조회 대상에서 제외함.
   *
   * @param cityId 대상 도시 ID
   * @return 공개 상세 또는 준비 중 안내. 도시가 없거나 지도에 표시할 수 없으면 빈 결과
   */
  public Optional<JsonNode> find(long cityId) {
    // 준비 중인지 공개 중인지에 따른 응답 필드 선택까지 SQL에서 마쳐 같은 시점의 본문과 안전정보를 읽음.
    return jdbc.sql(query).param("cityId", cityId)
        .query((row, n) -> mapper.readTree(row.getString("detail"))).optional();
  }


}
