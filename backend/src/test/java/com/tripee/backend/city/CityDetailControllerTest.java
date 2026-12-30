package com.tripee.backend.city;

import org.junit.jupiter.api.Tag;

import com.tripee.backend.controller.city.*;
import com.tripee.backend.service.city.*;
import com.tripee.backend.repository.city.*;


import java.util.Optional;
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

/** 공개 도시 상세 조회에서 잘못된 ID와 조회할 수 없는 도시를 구분해 응답하는지 검증함. */
@ActiveProfiles("postgres")
@WebMvcTest(CityDetailController.class)
@Tag("controller")
class CityDetailControllerTest {
  @Autowired MockMvc mvc;
  @MockitoBean CityDetailService cities;

  /**
   * 도시 ID가 양의 정수 표기나 허용 범위를 벗어나면 조회 서비스 호출 전에 400을 반환하는지 확인함.
   *
   * @param id 상세 조회 경로에 포함할 잘못된 도시 ID
   */
  @ParameterizedTest
  @ValueSource(strings = {"0", "01", "-1", "+1", "1.0", "a", "9223372036854775808"})
  void rejectsMalformedIdsBeforeQuerying(String id) throws Exception {
    mvc.perform(get("/api/v1/cities/{cityId}", id))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    verifyNoInteractions(cities);
  }

  /** 조회 결과가 없으면 캐시할 수 없는 404 응답에 도시 없음 코드를 담는지 확인함. */
  @Test
  void returnsTheSameProblemForEveryUnavailableCity() throws Exception {
    when(cities.find(Long.MAX_VALUE)).thenReturn(Optional.empty());
    mvc.perform(get("/api/v1/cities/{cityId}", Long.MAX_VALUE))
        .andExpect(status().isNotFound())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.code").value("CITY_NOT_FOUND"));
  }
}
