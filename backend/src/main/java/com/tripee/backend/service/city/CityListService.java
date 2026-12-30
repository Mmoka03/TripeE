package com.tripee.backend.service.city;

import com.tripee.backend.repository.city.CityListRepository;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 지도 표시와 검색에서 공통으로 사용할 도시 요약 목록을 조회함. */
@Service
@Profile("postgres")
public class CityListService {
  private final CityListRepository cities;

  public CityListService(CityListRepository cities) {
    this.cities = cities;
  }

  /** 국가 코드가 없으면 전체 대상 도시를, 지정하면 해당 국가의 도시를 조회함. */
  public List<CitySummary> list(String countryCode) {
    return cities.list(countryCode);
  }
}
