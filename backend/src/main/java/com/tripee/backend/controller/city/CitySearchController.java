package com.tripee.backend.controller.city;

import com.tripee.backend.common.exception.InvalidQueryException;
import com.tripee.backend.service.city.CityListService;
import com.tripee.backend.service.city.CitySearch;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 공개 지도에서 도시명과 국가명으로 검색할 수 있도록 입력을 검증함. */
@RestController
@Profile("postgres")
public class CitySearchController {
  /** 복합 지명 안의 공백은 보존하고 양끝의 유니코드 공백만 찾음. */
  private static final Pattern OUTER_WHITESPACE = Pattern.compile("(?U)^\\s+|\\s+$");
  private final CityListService cities;

  /**
   * 검색 후보와 지도에 보이는 도시가 일치하도록 지도 목록 서비스를 공유함.
   *
   * @param cities 지도에 표시되는 도시로 검색 범위를 제한하는 목록 서비스
   */
  public CitySearchController(CityListService cities) {
    this.cities = cities;
  }

  /**
   * 도시 상세 열기와 국가 단위 지도 이동을 구분하도록 검색 결과 유형을 {@code CITY}와 {@code COUNTRY}로 나눔.
   * 지도에 표시되는 도시와 소속 국가의 한글·영문명만 검색하며, 일치하는 곳이 없으면 빈 목록을 반환함.
   *
   * @param q 앞뒤 공백을 제외한 길이가 1~100자인 도시명 또는 국가명 검색어
   * @param limit 반환할 결과 수. 1~50이며 생략하면 10
   * @return 일치도 순으로 정렬된 도시와 국가 검색 결과
   * @throws InvalidQueryException 검색어가 비어 있거나 길이 또는 결과 수가 허용 범위를 벗어난 경우
   * @see "docs/backend/openapi-v1.json · searchDestinations"
   */
  @GetMapping("/api/v1/search")
  CitySearch search(@RequestParam("q") String q,
                    @RequestParam(name = "limit", required = false) String limit) {
    // 일반 공백뿐 아니라 유니코드 공백도 양끝에서 제거한 뒤 코드 포인트 수로 길이를 검사함.
    String query = OUTER_WHITESPACE.matcher(q).replaceAll("");
    if (query.isEmpty() || query.codePointCount(0, query.length()) > 100) {
      throw new InvalidQueryException("검색어는 앞뒤 공백을 제외하고 1~100자로 입력해 주세요.");
    }
    int resultLimit = parseLimit(limit);
    return CitySearch.fromVisibleCities(cities.list(null), query, resultLimit);
  }

  /**
   * 결과 수를 생략하면 10개로 설정하고 1개부터 50개까지 허용함.
   *
   * @param limit 요청에서 받은 결과 수 문자열. 미지정 시 {@code null}
   * @return 검색 결과를 자를 때 사용할 최대 건수
   * @throws InvalidQueryException 결과 수가 정수가 아니거나 1~50 범위를 벗어난 경우
   */
  private static int parseLimit(String limit) {
    if (limit == null) return 10;
    try {
      int value = Integer.parseInt(limit);
      if (value >= 1 && value <= 50) return value;
    } catch (NumberFormatException ignored) {
      // 범위 밖의 값과 같은 쿼리 오류로 처리함.
    }
    throw new InvalidQueryException("limit은 1~50 사이의 정수여야 합니다.");
  }
}
