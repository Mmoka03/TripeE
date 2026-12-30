package com.tripee.backend.admin;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import com.tripee.backend.model.admin.CityModels;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 관리자 HTTP 테스트에서 큰 식별자와 고정 시각, 공통 JSON 예시를 일관되게 사용하도록 제공함. */
final class AdminMockFixtures {
  // 자바스크립트의 안전한 정수 범위를 넘는 2⁵³ + 1을 사용해 식별자와 버전이 문자열로 전달되는지 확인함.
  static final String CITY = "9007199254740993";
  static final long CITY_ID = 9007199254740993L;
  static final long ACTOR = 3L;
  static final String VERSION = "9007199254740993";
  static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final JsonMapper JSON = new JsonMapper();
  /** 공통 JSON과 고정된 테스트 데이터를 정적 메서드로만 제공함. */
  private AdminMockFixtures() {}

  /**
   * 공통 응답 예시 파일을 매번 새로 읽어 지정한 이름의 JSON 노드를 반환함.
   *
   * @param name 예시 파일의 최상위 키
   * @return 새로 읽은 예시의 해당 값이며 키가 없으면 {@code null}
   */
  static JsonNode fixture(String name) {
    try (InputStream stream = AdminMockFixtures.class.getResourceAsStream("/admin/http-fixtures.json")) {
      if (stream == null) throw new IllegalStateException("HTTP fixture resource missing");
      return JSON.readTree(stream).get(name);
    } catch (IOException error) { throw new IllegalStateException(error); }
  }
  /**
   * 각 테스트의 JSON 문자열을 모의 요청이나 기대 응답에 사용할 수 있게 변환함.
   *
   * @param value 테스트 시나리오에서 작성한 JSON 문자열
   * @return 문자열에서 읽은 JSON 트리
   */
  static JsonNode body(String value) { return JSON.readTree(value); }
  /**
   * 관리 도시 응답 예시를 서비스가 반환하는 타입으로 변환함.
   *
   * @return 공통 예시의 {@code city} 항목에서 생성한 도시 객체
   */
  static CityModels.City city() { return JSON.treeToValue(fixture("city"), CityModels.City.class); }
}
