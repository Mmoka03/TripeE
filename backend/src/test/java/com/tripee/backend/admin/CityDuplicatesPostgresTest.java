package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SafetySourceCheckRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.service.admin.AdminCityService;
import java.time.OffsetDateTime;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest
@Import(ContractCaptureConfiguration.class)
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
class CityDuplicatesPostgresTest extends PostgresIntegrationTestBase {
  private static final String CITIES = "/api/v1/admin/cities";
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired AdminCityService service;
  @Autowired AdminCityRepository cities;
  @Autowired DraftRepository drafts;
  @Autowired SourceRepository sources;
  @Autowired SafetySourceCheckRepository checks;

  private ObjectNode input() {
    return (ObjectNode) json.readTree("""
        {"countryId":"1","nameKo":"중복 검수","nameEn":"Duplicate Test","tagline":null,
         "coordinates":{"latitude":32.4567895,"longitude":-134.7777775}}
        """);
  }

  private MockHttpServletRequestBuilder request(String path, ObjectNode body) throws Exception {
    var session = AdminTestSessions.authenticated("1", "A");
    return post(path).session(session).header("X-CSRF-TOKEN", AdminTestSessions.csrfFor(mvc, json, session))
        .contentType(MediaType.APPLICATION_JSON).content(body.toString());
  }

  @Test @Transactional
  void onlyConfirmedDistinctCitiesCanBeCreatedAndTheServerRechecksEveryConflict() throws Exception {
    var input = input();
    mvc.perform(request(CITIES + "/duplicates", input)).andExpect(status().isOk())
        .andExpect(jsonPath("$.items").isEmpty());
    var result = mvc.perform(request(CITIES, input)).andExpect(status().isCreated())
        .andExpect(jsonPath("$.city.coordinates.latitude").value(32.45679))
        .andExpect(jsonPath("$.city.coordinates.longitude").value(-134.777778)).andReturn();
    String id = json.readTree(result.getResponse().getContentAsByteArray()).at("/city/id").asString();
    input.put("nameKo", "다른 이름").put("nameEn", "ＤＵＰＬＩＣＡＴＥ  test");
    mvc.perform(request(CITIES + "/duplicates", input)).andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].id").value(id))
        .andExpect(jsonPath("$.items[0].nameMatch").value(true))
        .andExpect(jsonPath("$.items[0].coordinateMatch").value(true));
    var exact = input.deepCopy();
    exact.putArray("confirmedCityIds").add(id);
    mvc.perform(request(CITIES, exact)).andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CITY_DUPLICATE"));
    var noPoint = input.deepCopy().putNull("coordinates");
    mvc.perform(request(CITIES, noPoint)).andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CITY_COORDINATES_REQUIRED"));
    input.put("nameEn", "Another city");
    mvc.perform(request(CITIES, input)).andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CITY_CONFIRM_REQUIRED"));
    input.putArray("confirmedCityIds").add(id);
    mvc.perform(request(CITIES, input)).andExpect(status().isCreated());
    mvc.perform(request(CITIES, input)).andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("CITY_DUPLICATE"));
  }

  @Test
  void simultaneousCreatesSerializeOnCountryAndInsertOnlyOneDraft() throws Exception {
    var input = input().put("nameKo", "동시 검수").put("nameEn", "Concurrent test");
    ((ObjectNode) input.get("coordinates")).put("latitude", -21.991111);
    var ready = new CyclicBarrier(2);
    var createdIds = new java.util.concurrent.ConcurrentLinkedQueue<Long>();
    Callable<String> create = () -> {
      ready.await(10, TimeUnit.SECONDS);
      try {
        createdIds.add(Long.parseLong(service.create(input, 1).city().id()));
        return "CREATED";
      } catch (ApiException e) {
        return e.code();
      }
    };
    try (var pool = Executors.newFixedThreadPool(2)) {
      var a = pool.submit(create);
      var b = pool.submit(create);
      assertThat(java.util.List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder("CREATED", "CITY_DUPLICATE");
      assertThat(service.duplicates(input).items()).hasSize(1);
    } finally {
      for (long id : createdIds) cities.delete(id, 1);
    }
  }

  @Test @Transactional
  void safetyQueueShowsCityNameOnlyForCityChecks() throws Exception {
    var session = AdminTestSessions.authenticated("1", "A");
    long city = cities.create(1, 1, "점검 도시", null, null, null, null).cityId();
    String url = "https://example.org/check/queue";
    var source = sources.create(url, "점검 출처", "기관", "GOVERNMENT", "WEBSITE", null);
    var input = json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION","displayOrder":1,
         "sources":[{"sourceDocumentId":"%s","evidenceNote":"원문 확인","reviewAction":"CONFIRM"}]}]}
        """.formatted(source.id()));
    drafts.createPublishedSafety(city, 1, null, input);
    drafts.createPublishedCountrySafety(1, 1, null, input);
    var slot = OffsetDateTime.now();
    checks.record(checks.claim(url, slot), slot, null);
    var response = mvc.perform(get("/api/v1/admin/safety-source-checks").session(session))
        .andExpect(status().isOk()).andReturn();
    var items = json.readTree(response.getResponse().getContentAsByteArray()).get("items");
    assertThat(items.values()).filteredOn(item -> source.id().equals(item.get("sourceDocumentId").asString()))
        .hasSize(2).allSatisfy(item -> {
          if (item.get("cityId").isNull()) assertThat(item.get("cityName").isNull()).isTrue();
          else assertThat(item.get("cityName").asString()).isEqualTo("점검 도시");
        });
  }
}
