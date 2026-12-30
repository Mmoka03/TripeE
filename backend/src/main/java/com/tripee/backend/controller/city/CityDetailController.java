package com.tripee.backend.controller.city;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.service.city.CityDetailService;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 공개 도시의 상세 정보와 안전정보를 조회하는 진입점임. */
@RestController
@Profile("postgres")
public class CityDetailController {
  /** 숫자로 변환하기 전에 부호나 선행 0이 붙은 도시 ID를 걸러 냄. */
  private static final Pattern CITY_ID = Pattern.compile("[1-9][0-9]{0,18}");
  private final CityDetailService cities;

  /**
   * 경로에서 읽은 도시 ID로 공개 범위에 맞는 상세 정보를 조회하도록 구성함.
   *
   * @param cities 공개 상태에 맞춰 상세 정보의 완전성을 검사하는 서비스
   */
  public CityDetailController(CityDetailService cities) {
    this.cities = cities;
  }

  /**
   * 사용자가 지도나 검색 결과에서 도시를 선택했을 때 보여 줄 상세 정보를 조회함.
   * 공개 도시는 사진이 모두 차단돼도 현재 게시된 본문과 최신 안전정보를 함께 제공함.
   * 준비 중인 도시는 기본 정보와 안내만 제공하고 비공개·삭제된 도시는 404로 처리함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @return 공개 도시의 상세 정보 또는 준비 중인 도시의 기본 정보와 안내 문구
   * @throws ApiException ID가 잘못되었거나 공개 조회 대상이 아니거나 필수 게시 정보가 손상된 경우
   * @see "docs/backend/openapi-v1.json · getCity"
   */
  @GetMapping("/api/v1/cities/{cityId}")
  public JsonNode detail(@PathVariable("cityId") String cityId) {
    return cities.find(parseId(cityId)).orElseThrow(() ->
        new ApiException(HttpStatus.NOT_FOUND, "CITY_NOT_FOUND", "도시를 찾을 수 없어요."));
  }

  /**
   * 경로의 도시 ID가 양의 정수 범위인지 검사함.
   *
   * @param input 경로에서 받은 도시 식별자 문자열
   * @return PostgreSQL bigint 범위의 양수 ID
   * @throws ApiException ID 형식이 잘못되었거나 숫자 범위를 벗어난 경우
   */
  private static long parseId(String input) {
    if (CITY_ID.matcher(input).matches()) {
      try {
        return Long.parseLong(input);
      } catch (NumberFormatException ignored) {
        // 19자리라도 PostgreSQL bigint 최댓값을 넘을 수 있음.
      }
    }
    throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "도시 ID 형식을 확인해 주세요.");
  }
}
