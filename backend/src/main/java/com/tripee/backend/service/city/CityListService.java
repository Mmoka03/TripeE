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

  /**
   * 지도와 검색에 공통으로 쓰는 도시 조회 저장소를 연결함.
   *
   * @param cities 공개 조건과 국가 필터를 적용할 저장소
   */
  public CityListService(CityListRepository cities) {
    this.cities = cities;
  }

  /**
   * 국가 코드가 없으면 전체 대상 도시를, 지정하면 해당 국가의 도시를 조회함.
   *
   * @param countryCode 조회할 국가의 두 글자 코드, 전체 국가 조회 시 {@code null}
   * @return 지도에 표시할 수 있는 도시 요약 전체, 대상이 없으면 빈 목록
   */
  public List<CitySummary> list(String countryCode) {
    return cities.list(countryCode);
  }
}
