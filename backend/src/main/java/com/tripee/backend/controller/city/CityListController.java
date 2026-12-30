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

  public CityListController(CityListService cities) {
    this.cities = cities;
  }

  /** 국가 코드가 주어지면 해당 국가로 범위를 좁혀 지도에 표시할 도시를 조회함. */
  @GetMapping("/api/v1/cities")
  public CityList list(@RequestParam(name = "countryCode", required = false) @Pattern(regexp = "[A-Z]{2}") String countryCode) {
    return new CityList(cities.list(countryCode));
  }

  public record CityList(List<CitySummary> items) {}
}
