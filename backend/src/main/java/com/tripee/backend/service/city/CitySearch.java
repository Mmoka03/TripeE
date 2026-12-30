package com.tripee.backend.service.city;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 지도에 표시되는 도시를 기준으로 도시와 국가를 함께 검색하고 관련도 순으로 정렬함. */
public record CitySearch(List<CitySearch.Result> items) {
  /** 도시와 국가 결과가 공유하는 유형 구분자를 정의함. */
  public sealed interface Result permits CityResult, CountryResult {
    String type();
  }

  public record CityResult(String type, CitySummary city) implements Result {}
  /** 국가별로 검색어 일치 여부와 무관하게 지도에 표시되는 전체 도시 수를 제공함. */
  public record CountryResult(String type, CitySummary.Country country, int visibleCityCount) implements Result {}
  private record Match(int rank, long id, Result result) {}

  /** 국가별 표시 도시 수를 집계하고 일치 순위, 결과 유형, 숫자 ID 순으로 정렬해 개수를 제한함. */
  public static CitySearch fromVisibleCities(List<CitySummary> cities, String query, int limit) {
    String term = query.toLowerCase(Locale.ROOT);
    List<Match> matches = new ArrayList<>();
    Map<CitySummary.Country, Integer> visibleCityCounts = new HashMap<>();
    for (CitySummary city : cities) {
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

  private static final int NO_MATCH = 3;

  /** 한국어와 영어 이름 중 검색어와 더 잘 일치하는 쪽의 순위를 선택함. */
  private static int matchRank(String nameKo, String nameEn, String term) {
    return Math.min(matchRank(nameKo, term), matchRank(nameEn, term));
  }

  /** 대소문자를 구분하지 않고 전체 일치, 접두어 일치, 부분 일치 순으로 우선함. */
  private static int matchRank(String name, String term) {
    String normalized = name.toLowerCase(Locale.ROOT);
    if (normalized.equals(term)) return 0;
    if (normalized.startsWith(term)) return 1;
    if (normalized.contains(term)) return 2;
    return NO_MATCH;
  }
}
