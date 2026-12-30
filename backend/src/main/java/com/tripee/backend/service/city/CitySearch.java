package com.tripee.backend.service.city;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 지도에 표시되는 도시를 기준으로 도시와 국가를 함께 검색하고 관련도 순으로 정렬함.
 *
 * @param items 일치 순위로 정렬된 도시와 국가 목록, 검색 결과가 없으면 빈 목록
 */
public record CitySearch(List<CitySearch.Result> items) {
  /** 도시와 국가 결과가 공유하는 유형 구분자를 정의함. */
  public sealed interface Result permits CityResult, CountryResult {
    /**
     * 검색 결과를 선택했을 때 도시 상세 열기와 국가 이동을 구분함.
     *
     * @return 도시의 경우 {@code CITY}, 국가의 경우 {@code COUNTRY}
     */
    String type();
  }

  /**
   * 선택한 도시의 상세 정보를 열고 좌표로 이동하는 데 필요한 결과임.
   *
   * @param type 도시 결과 구분자 {@code CITY}
   * @param city 일치한 도시 요약
   */
  public record CityResult(String type, CitySummary city) implements Result {}
  /**
   * 국가별로 검색어 일치 여부와 무관하게 지도에 표시되는 전체 도시 수를 제공함.
   *
   * @param type 국가 결과 구분자 {@code COUNTRY}
   * @param country 일치한 국가의 식별자, 코드와 이름
   * @param visibleCityCount 해당 국가의 표시 가능한 전체 도시 수
   */
  public record CountryResult(String type, CitySummary.Country country, int visibleCityCount) implements Result {}
  /**
   * 동일한 이름이 반복되어도 일관된 검색 순서를 정할 수 있게 함.
   *
   * @param rank 이름과 검색어의 일치 순위, 낮을수록 우선함
   * @param id 동순위·동일 유형의 정렬에 쓸 숫자 ID
   * @param result 실제로 반환할 도시 또는 국가
   */
  private record Match(int rank, long id, Result result) {}

  /**
   * 국가별 표시 도시 수를 집계하고 일치 순위, 결과 유형, 숫자 ID 순으로 정렬해 개수를 제한함.
   *
   * @param cities 지도에 표시할 수 있는 전체 도시
   * @param query 앞뒤 공백을 제거한 검색어
   * @param limit 도시와 국가를 합쳐 반환할 최대 개수
   * @return 일치 순위에 따라 개수를 제한한 통합 검색 결과
   */
  public static CitySearch fromVisibleCities(List<CitySummary> cities, String query, int limit) {
    String term = query.toLowerCase(Locale.ROOT);
    List<Match> matches = new ArrayList<>();
    Map<CitySummary.Country, Integer> visibleCityCounts = new HashMap<>();
    for (CitySummary city : cities) {
      // 검색어에 맞는 도시만 세면 국가명으로 검색할 때 표시 가능한 도시 수가 실제보다 적어짐.
      visibleCityCounts.merge(city.country(), 1, Integer::sum);
      int rank = matchRank(city.nameKo(), city.nameEn(), term);
      if (rank < NO_MATCH) {
        matches.add(new Match(rank, Long.parseLong(city.id()), new CityResult("CITY", city)));
      }
    }
    visibleCityCounts.forEach((country, count) -> {
      int rank = matchRank(country.nameKo(), country.nameEn(), term);
      if (rank < NO_MATCH) {
        matches.add(new Match(rank, Long.parseLong(country.id()), new CountryResult("COUNTRY", country, count)));
      }
    });
    return new CitySearch(matches.stream()
        .sorted(Comparator.comparingInt(Match::rank)
            .thenComparing(match -> match.result().type())
            .thenComparingLong(Match::id))
        .limit(limit)
        .map(Match::result)
        .toList());
  }

  /** 일치도 순위를 매길 때 검색 결과에서 제외할 후보를 구별하는 값임. */
  private static final int NO_MATCH = 3;

  /**
   * 한국어와 영어 이름 중 검색어와 더 잘 일치하는 쪽의 순위를 선택함.
   *
   * @param nameKo 비교할 한국어 이름
   * @param nameEn 비교할 영어 이름
   * @param term 소문자로 정규화한 검색어
   * @return 두 이름 중 우선순위가 높은 일치 점수
   */
  private static int matchRank(String nameKo, String nameEn, String term) {
    return Math.min(matchRank(nameKo, term), matchRank(nameEn, term));
  }

  /**
   * 대소문자를 구분하지 않고 전체 일치, 접두어 일치, 부분 일치 순으로 우선함.
   *
   * @param name 검색 대상 도시명 또는 국가명
   * @param term 소문자로 정규화한 검색어
   * @return 전체 일치 0, 접두어 일치 1, 부분 일치 2, 불일치 3
   */
  private static int matchRank(String name, String term) {
    String normalized = name.toLowerCase(Locale.ROOT);
    if (normalized.equals(term)) return 0;
    if (normalized.startsWith(term)) return 1;
    if (normalized.contains(term)) return 2;
    return NO_MATCH;
  }
}
