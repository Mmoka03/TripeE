package com.tripee.backend.repository.city;

import com.tripee.backend.service.city.CitySummary;
import java.util.List;

/** 사용자에게 표시할 도시 목록을 국가별로 조회함. */
public interface CityListRepository {
  /**
   * 국가 코드를 생략하면 모든 국가에서 공개 또는 준비 중인 도시의 요약을 조회함.
   *
   * @param countryCode 필터링할 국가 코드. 전체 국가를 조회할 때는 {@code null}
   * @return 지도에 표시 가능한 도시 요약을 도시 ID 오름차순으로 담은 목록
   */
  List<CitySummary> list(String countryCode);
}
