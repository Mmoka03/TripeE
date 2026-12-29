package com.tripee.backend.admin;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import com.tripee.backend.model.admin.CityModels;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

final class AdminMockFixtures {
  static final String CITY = "9007199254740993";
  static final long CITY_ID = 9007199254740993L;
  static final long ACTOR = 3L;
  static final String VERSION = "9007199254740993";
  static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
  private static final JsonMapper JSON = new JsonMapper();
  private AdminMockFixtures() {}

  static JsonNode fixture(String name) {
    try (InputStream stream = AdminMockFixtures.class.getResourceAsStream("/admin/http-fixtures.json")) {
      if (stream == null) throw new IllegalStateException("HTTP fixture resource missing");
      return JSON.readTree(stream).get(name);
    } catch (IOException error) { throw new IllegalStateException(error); }
  }
  static JsonNode body(String value) { return JSON.readTree(value); }
  static CityModels.City city() { return JSON.treeToValue(fixture("city"), CityModels.City.class); }
}
