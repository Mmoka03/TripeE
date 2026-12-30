package com.tripee.backend.city;

import org.junit.jupiter.api.Tag;

import com.tripee.backend.controller.city.*;
import com.tripee.backend.service.city.*;
import com.tripee.backend.repository.city.*;


import java.math.BigDecimal;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 도시와 국가를 함께 검색할 때 검색어 처리, 결과 정렬과 건수 제한을 검증함. */
@ActiveProfiles("postgres")
@WebMvcTest(CitySearchController.class)
@Tag("controller")
class CitySearchControllerTest {
  private static final String URL = "/api/v1/search";
  private static final CitySummary.Country COUNTRY = new CitySummary.Country("9", "JP", "일본", "Japan");

  @Autowired MockMvc mvc;
  @MockitoBean CityListService cities;

  /** 공백과 대소문자를 정리한 뒤 정확히 일치하는 결과를 우선하고 동순위는 유형과 숫자 ID로 정렬하는지 확인함. */
  @Test
  void ranksVisibleDestinationsByExactPrefixAndSubstringThenByTypeAndNumericId() throws Exception {
    when(cities.list(null)).thenReturn(List.of(
        city("100", "West Japan"), city("11", "Japan A"), city("2", "Japan B"),
        city("9007199254740993", "Japan")));

    mvc.perform(get(URL).param("q", "  jApAn  ").param("limit", "4"))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.items.length()").value(4))
        .andExpect(jsonPath("$.items[0].type").value("CITY"))
        .andExpect(jsonPath("$.items[0].city.id").value("9007199254740993"))
        .andExpect(jsonPath("$.items[0].city.coordinates.latitude").value(35))
        .andExpect(jsonPath("$.items[0].country").doesNotExist())
        .andExpect(jsonPath("$.items[1].type").value("COUNTRY"))
        .andExpect(jsonPath("$.items[1].country.code").value("JP"))
        .andExpect(jsonPath("$.items[1].visibleCityCount").value(4))
        .andExpect(jsonPath("$.items[1].city").doesNotExist())
        .andExpect(jsonPath("$.items[2].city.id").value("2"))
        .andExpect(jsonPath("$.items[3].city.id").value("11"));
  }

  /** 한글 이름의 일부로 검색할 수 있고 퍼센트 기호가 모든 항목에 일치하지 않는지 확인함. */
  @Test
  void matchesKoreanSubstringsAndReturnsAnEmptyListForLiteralWildcards() throws Exception {
    when(cities.list(null)).thenReturn(List.of(city("1", "Kyoto")));
    mvc.perform(get(URL).param("q", "토")).andExpect(jsonPath("$.items[0].city.nameKo").value("교토"));
    mvc.perform(get(URL).param("q", "%")).andExpect(jsonPath("$.items").isEmpty());
  }

  /** 건수 제한을 생략하면 일치하는 도시가 12곳이어도 정렬된 상위 10곳만 응답하는지 확인함. */
  @Test
  void returnsAtMostTenResultsWhenLimitIsOmitted() throws Exception {
    when(cities.list(null)).thenReturn(IntStream.rangeClosed(1, 12)
        .mapToObj(id -> city(String.valueOf(id), "Kyoto")).toList());
    mvc.perform(get(URL).param("q", "교토"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(10))
        .andExpect(jsonPath("$.items[9].city.id").value("10"));
  }

  /**
   * 검색 건수가 1~50 범위를 벗어나거나 정수 형식이 아니면 데이터 조회 전에 거절하는지 확인함.
   *
   * @param limit 허용 범위나 숫자 형식에 맞지 않는 결과 수 제한값
   */
  @ParameterizedTest
  @ValueSource(strings = {"0", "51", "1.5", "", "xyz"})
  void rejectsInvalidLimitsBeforeReadingData(String limit) throws Exception {
    mvc.perform(get(URL).param("q", "교토").param("limit", limit))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_QUERY"));
    verifyNoInteractions(cities);
  }

  /** 검색어가 누락되거나 공백뿐이거나 100자를 초과하면 서비스 호출 없이 400을 반환하는지 확인함. */
  @Test
  void requiresOneToOneHundredCharactersAfterTrimming() throws Exception {
    mvc.perform(get(URL)).andExpect(status().isBadRequest());
    for (String invalid : List.of("  ", "가".repeat(101))) {
      mvc.perform(get(URL).param("q", invalid))
          .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_QUERY"));
    }
    verifyNoInteractions(cities);
  }

  /**
   * 검색 결과의 이름 일치 순위와 ID 순서를 검사하기 위해 한국어 이름과 좌표를 고정함.
   *
   * @param id 동일 순위의 결과를 구분할 도시 ID
   * @param nameEn 검색어와 비교할 영어 이름
   * @return 고정된 국가에 속한 준비 중 도시 요약
   */
  private static CitySummary city(String id, String nameEn) {
    return new CitySummary(id, COUNTRY, "교토", nameEn,
        new CitySummary.Coordinates(BigDecimal.valueOf(35), BigDecimal.valueOf(135)),
        CityVisibility.PREPARING);
  }
}
