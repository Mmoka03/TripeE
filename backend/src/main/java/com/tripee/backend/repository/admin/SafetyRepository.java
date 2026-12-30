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

/** 관리자가 검토할 도시 및 국가 단위 안전정보의 게시본과 게시자 정보를 조회함. */
@Repository
@Profile("postgres")
public class SafetyRepository {
  private final JdbcClient jdbc;
  private final ObjectMapper json;

  /** 도시 조회와 전국 공지 조회에서 공통으로 사용하는 안전 게시본의 JSON 표현식임. */
  private final String adminFields;
  /** 이전 전국 공지와 대조하기 위해 기준 버전 ID를 추가한 표현식임. */
  private final String countryFields;

  /**
   * 도시와 국가의 안전정보 조회에 공용 JSON 표현식을 준비함.
   *
   * @param jdbc 호출자의 트랜잭션에 참여하는 JDBC 클라이언트
   * @param json 쿼리 결과를 안전정보 JSON 트리로 읽을 매퍼
   * @param sql 게시 정보와 검수 출처를 조합하는 SQL 표현식 리소스
   * @throws IOException 안전정보 조회 SQL을 읽을 수 없는 경우
   */
  public SafetyRepository(JdbcClient jdbc, ObjectMapper json,
      @Value("classpath:sql/safety-current.sql") Resource sql) throws IOException {
    this.jdbc = jdbc;
    this.json = json;
    this.adminFields = sql.getContentAsString(StandardCharsets.UTF_8);
    this.countryFields = adminFields + " || jsonb_build_object('baseRevisionId', sr.base_revision_id::text)";
  }

  /**
   * 도시의 공개 상태와 별개로 도시가 참조하는 안전 게시본을 조회하며 미게시 도시도 결과에 포함함.
   *
   * @param cityId 대상 도시 ID
   * @return 도시가 없으면 빈 결과. 미게시 상태의 도시는 버전 ID가 비어 있는 안전정보 객체
   */
  public Optional<JsonNode> current(long cityId) {
    // 최초 게시 전에도 비어 있는 버전의 ETag를 발급할 수 있도록 도시 행을 유지함.
    return read(jdbc.sql("SELECT " + adminFields + """
        FROM city c LEFT JOIN safety_revision sr ON sr.id=c.published_safety_revision_id
        LEFT JOIN admin_account a ON a.id=sr.published_by WHERE c.id=:city
        """).param("city", cityId));
  }

  /**
   * 같은 국가의 안전정보 게시가 겹치지 않도록 국가 코드에 해당하는 행을 잠그고 ID를 반환함.
   *
   * @param code 안전정보를 관리할 국가 코드
   * @return 잠근 국가의 ID. 등록되지 않은 국가 코드면 빈 결과
   */
  public Optional<Long> lockCountry(String code) {
    return jdbc.sql("SELECT id FROM country WHERE code=:code FOR UPDATE")
        .param("code", code).query(Long.class).optional();
  }

  /**
   * 국가별 게시 완료 리비전 중 ID가 가장 큰 항목과 그 기준 리비전 ID를 조회함.
   *
   * @param code 안전정보를 관리할 국가 코드
   * @return 국가가 없으면 빈 결과. 공지가 아직 없으면 버전 ID가 비어 있는 안전정보 객체
   */
  public Optional<JsonNode> currentForCountry(String code) {
    return read(jdbc.sql("SELECT " + countryFields + """
         FROM country c LEFT JOIN LATERAL (
           SELECT * FROM safety_revision WHERE country_id=c.id AND published_at IS NOT NULL ORDER BY id DESC LIMIT 1
         ) sr ON true LEFT JOIN admin_account a ON a.id=sr.published_by WHERE c.code=:code
        """).param("code", code));
  }

  /**
   * 국가 코드와 리비전 ID가 모두 일치하는 게시 완료 안전정보만 반환함.
   *
   * @param code 안전정보를 관리할 국가 코드
   * @param revisionId 조회할 국가 안전정보 리비전 ID
   * @return 지정한 공지의 게시 정보. 다른 국가의 버전이거나 미게시 상태면 빈 결과
   */
  public Optional<JsonNode> countryRevision(String code, long revisionId) {
    return read(jdbc.sql("SELECT " + countryFields + """
         FROM safety_revision sr JOIN country c ON c.id=sr.country_id
         JOIN admin_account a ON a.id=sr.published_by
         WHERE c.code=:code AND sr.id=:revision AND sr.published_at IS NOT NULL
        """).param("code", code).param("revision", revisionId));
  }

  /**
   * 공통 조회식의 첫 열을 안전정보 응답으로 변환함.
   *
   * @param statement 도시 또는 국가 범위를 바인딩한 단건 조회문
   * @return JSON 트리로 읽은 안전정보 한 건. 조회된 행이 없으면 빈 결과
   */
  private Optional<JsonNode> read(JdbcClient.StatementSpec statement) {
    return statement.query((r,n) -> json.readTree(r.getString(1))).optional();
  }
}
