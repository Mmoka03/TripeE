package com.tripee.backend.service.city;

import java.math.BigDecimal;

/** 지도와 검색에서 공유하는 도시 이름, 소속 국가, 좌표 및 공개 상태를 담음. */
public record CitySummary(String id, Country country, String nameKo, String nameEn,
                   Coordinates coordinates, CityVisibility visibility) {
  public record Country(String id, String code, String nameKo, String nameEn) {}
  public record Coordinates(BigDecimal latitude, BigDecimal longitude) {}
}
