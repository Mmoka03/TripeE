package com.tripee.backend.controller.city;

import com.tripee.backend.service.city.CityListService;
import com.tripee.backend.service.city.CitySummary;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 국가별 지도에 표시할 도시 목록을 제공함. */
@RestController
@Profile("postgres")
public class CityListController {
  private final CityListService cities;

  /**
   * 지도에 표시할 도시를 전체 또는 국가별로 조회하도록 구성함.
   *
   * @param cities 공개 지도에 표시할 수 있는 도시의 요약 조회 서비스
   */
  public CityListController(CityListService cities) {
    this.cities = cities;
  }

  /**
   * 지도에 핀을 그릴 때 공개 도시와 표시 가능한 준비 중 도시를 한 번에 조회함.
   * 국가를 선택하면 {@code countryCode}로 범위를 좁히며, 결과를 페이지로 나누지 않음.
   *
   * @param countryCode 영문 대문자 두 자리 국가 코드. 생략하면 모든 국가가 대상
   * @return 도시별 위치, 국가와 공개 상태를 포함하는 전체 지도 핀 목록
   * @see "docs/backend/openapi-v1.json · listVisibleCities"
   */
  @GetMapping("/api/v1/cities")
  public CityList list(@RequestParam(name = "countryCode", required = false) @Pattern(regexp = "[A-Z]{2}") String countryCode) {
    return new CityList(cities.list(countryCode));
  }

  /**
   * 지도 표시 대상 전체를 한 번에 전달함.
   *
   * @param items 지도에 표시 가능한 도시 요약. 표시할 도시가 없으면 빈 목록
   */
  public record CityList(List<CitySummary> items) {}
}
