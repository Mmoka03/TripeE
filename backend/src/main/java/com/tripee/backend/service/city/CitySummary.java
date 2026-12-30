package com.tripee.backend.service.city;

import java.math.BigDecimal;

/**
 * 지도와 검색에서 공유하는 도시 이름, 소속 국가, 좌표 및 공개 상태를 담음.
 *
 * @param id 도시 ID의 문자열 표현
 * @param country 도시가 속한 국가 정보
 * @param nameKo 도시의 한국어 이름
 * @param nameEn 도시의 영어 이름
 * @param coordinates 도시 핀과 검색 결과 이동에 사용할 좌표
 * @param visibility 지도 노출 여부와 상세 안내를 구분하는 공개 상태
 */
public record CitySummary(String id, Country country, String nameKo, String nameEn,
                   Coordinates coordinates, CityVisibility visibility) {
  /**
   * 도시가 속한 국가를 지도와 검색에서 동일하게 표시함.
   *
   * @param id 국가 ID의 문자열 표현
   * @param code 국가 단위 조회와 지도 범위 선택에 쓸 국가 코드
   * @param nameKo 국가의 한국어 이름
   * @param nameEn 국가의 영어 이름
   */
  public record Country(String id, String code, String nameKo, String nameEn) {}
  /**
   * 지도에서 도시의 위치를 표현하는 위도와 경도임.
   *
   * @param latitude 위도(도), 북위가 양수
   * @param longitude 경도(도), 동경이 양수
   */
  public record Coordinates(BigDecimal latitude, BigDecimal longitude) {}
}
