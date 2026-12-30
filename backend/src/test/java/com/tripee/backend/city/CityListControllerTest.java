package com.tripee.backend.city;

import org.junit.jupiter.api.Tag;

import com.tripee.backend.controller.city.*;
import com.tripee.backend.service.city.*;
import com.tripee.backend.repository.city.*;


import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 지도용 도시 목록 API의 국가 코드 필터와 공개 응답 형식을 검증함. */
@ActiveProfiles("postgres")
@WebMvcTest(CityListController.class)
@Tag("controller")
class CityListControllerTest {
  @Autowired MockMvc mvc;
  @MockitoBean CityListService cities;

  /** 국가별 지도 응답에는 큰 도시 ID를 문자열로 담고 지도 표시에 필요한 필드만 제공하는지 확인함. */
  @Test
  void returnsMapMarkersWithStringIdsAndOnlyPublicFields() throws Exception {
    var japan = new CitySummary.Country("7", "JP", "일본", "Japan");
    var point = new CitySummary.Coordinates(new BigDecimal("35.01"), new BigDecimal("135.77"));
    when(cities.list("JP")).thenReturn(List.of(
        new CitySummary("9007199254740993", japan, "교토", "Kyoto", point, CityVisibility.PREPARING)));

    mvc.perform(get("/api/v1/cities").param("countryCode", "JP"))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(content().json("""
            {"items":[{
              "id":"9007199254740993", "nameKo":"교토", "nameEn":"Kyoto",
              "country":{"id":"7","code":"JP","nameKo":"일본","nameEn":"Japan"},
              "coordinates":{"latitude":35.01,"longitude":135.77}, "visibility":"PREPARING"
            }]}
            """, JsonCompareMode.STRICT));
  }

  /** 표시할 도시가 없으면 목록을 빈 배열로 반환하는지 확인함. */
  @Test
  void emptyMapIsAnEmptyArray() throws Exception {
    mvc.perform(get("/api/v1/cities"))
        .andExpect(status().isOk())
        .andExpect(content().json("{\"items\":[]}", JsonCompareMode.STRICT));
  }

  /** DB 조회 실패 시 내부 오류 문구를 숨기고 추적 ID와 사용자 안내 문구를 반환하는지 확인함. */
  @Test
  void reportsDatabaseFailuresWithoutExposingInternalDetails() throws Exception {
    when(cities.list(null)).thenThrow(new DataAccessResourceFailureException("private database details"));
    mvc.perform(get("/api/v1/cities"))
        .andExpect(status().isInternalServerError())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
        .andExpect(jsonPath("$.detail").value("데이터를 조회할 수 없습니다."))
        .andExpect(jsonPath("$.traceId").isNotEmpty());
  }

  /**
   * 빈 값, 소문자 또는 세 글자 국가 코드는 도시 목록을 조회하기 전에 거절하는지 확인함.
   *
   * @param invalidCode 대문자 두 글자 규칙을 위반한 국가 코드
   */
  @ParameterizedTest
  @ValueSource(strings = {"", "jp", "JPN"})
  void rejectsInvalidCountryCodesBeforeQuerying(String invalidCode) throws Exception {
    mvc.perform(get("/api/v1/cities").param("countryCode", invalidCode))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value("about:blank"))
        .andExpect(jsonPath("$.code").value("INVALID_QUERY"));
    verifyNoInteractions(cities);
  }
}
