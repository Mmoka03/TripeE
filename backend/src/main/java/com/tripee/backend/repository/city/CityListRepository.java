package com.tripee.backend.repository.city;

import com.tripee.backend.service.city.CitySummary;
import java.util.List;

/** 사용자에게 표시할 도시 목록을 국가별로 조회함. */
public interface CityListRepository {
  /** 국가 코드를 생략하면 모든 국가에서 공개 또는 준비 중인 도시의 요약을 조회함. */
  List<CitySummary> list(String countryCode);
}
