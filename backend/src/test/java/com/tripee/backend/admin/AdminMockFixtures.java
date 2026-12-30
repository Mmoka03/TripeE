package com.tripee.backend.admin;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import com.tripee.backend.model.admin.CityModels;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 관리자 HTTP 테스트에서 큰 식별자와 고정 시각, 공통 JSON 예시를 일관되게 사용하도록 제공함. */
final class AdminMockFixtures {
  static final String CITY = "9007199254740993";
  static final long CITY_ID = 9007199254740993L;
  static final long ACTOR = 3L;
  static final String VERSION = "9007199254740993";
  static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final JsonMapper JSON = new JsonMapper();
  private AdminMockFixtures() {}

  /** 공통 응답 예시 파일을 매번 새로 읽어 지정한 이름의 JSON 노드를 반환함. */
  static JsonNode fixture(String name) {
    try (InputStream stream = AdminMockFixtures.class.getResourceAsStream("/admin/http-fixtures.json")) {
      if (stream == null) throw new IllegalStateException("HTTP fixture resource missing");
      return JSON.readTree(stream).get(name);
    } catch (IOException error) { throw new IllegalStateException(error); }
  }
  static JsonNode body(String value) { return JSON.readTree(value); }
  static CityModels.City city() { return JSON.treeToValue(fixture("city"), CityModels.City.class); }
}
