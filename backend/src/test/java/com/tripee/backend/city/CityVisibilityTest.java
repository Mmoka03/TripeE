package com.tripee.backend.city;

import org.junit.jupiter.api.Tag;

import com.tripee.backend.controller.city.*;
import com.tripee.backend.service.city.*;
import com.tripee.backend.repository.city.*;


import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 도시의 공개 상태와 지도 표시 여부 사이의 규칙을 검증함. */
@Tag("service")
class CityVisibilityTest {
  /**
   * 공개 도시와 준비 중인 도시는 지도에 포함하고 비공개 도시는 제외하는지 확인함.
   *
   * @param visibility 지도 표시 여부를 판정할 도시 공개 상태
   * @param expected 해당 상태의 도시가 공개 지도에 나타나야 하는지 여부
   */
  @ParameterizedTest
  @CsvSource({"PUBLIC, true", "PREPARING, true", "HIDDEN, false"})
  void determinesWhetherACityAppearsOnThePublicMap(CityVisibility visibility, boolean expected) {
    assertEquals(expected, visibility.appearsOnPublicMap());
  }
}
