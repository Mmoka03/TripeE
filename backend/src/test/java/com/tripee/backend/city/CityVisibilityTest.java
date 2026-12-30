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
  /** 공개 도시와 준비 중인 도시는 지도에 포함하고 비공개 도시는 제외하는지 확인함. */
  @ParameterizedTest
  @CsvSource({"PUBLIC, true", "PREPARING, true", "HIDDEN, false"})
  void determinesWhetherACityAppearsOnThePublicMap(CityVisibility visibility, boolean expected) {
    assertEquals(expected, visibility.appearsOnPublicMap());
  }
}
