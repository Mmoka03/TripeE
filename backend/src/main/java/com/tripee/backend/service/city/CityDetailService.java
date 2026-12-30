package com.tripee.backend.service.city;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.city.CityDetailRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/** 조회한 공개 도시 상세 정보가 사용자에게 제공할 필수 내용을 갖췄는지 검사함. */
@Service
@Profile("postgres")
public class CityDetailService {
  private final CityDetailRepository cities;

  /**
   * 공개 도시와 준비 중 도시의 응답을 조회할 저장소를 연결함.
   *
   * @param cities 공개 범위에 따라 상세 데이터를 조합하는 저장소
   */
  public CityDetailService(CityDetailRepository cities) {
    this.cities = cities;
  }

  /**
   * 조회 결과가 있는 경우 공개 상태에 맞는 완전성 검사를 거침.
   *
   * @param cityId 처리 대상 도시 ID
   * @return 공개 상세 또는 준비 중 안내, 표시 대상이 아니면 빈 {@code Optional}
   * @throws ApiException 공개본에 필수 콘텐츠나 검증에 필요한 값이 없는 경우
   */
  public Optional<JsonNode> find(long cityId) {
    return cities.find(cityId).map(CityDetailService::verifyPublishedFields);
  }

  /**
   * 공개 도시는 필수 콘텐츠와 출처를 검증하되 게시 후 사진이 전부 차단된 경우도 허용함.
   *
   * @param detail 공개 조회용으로 조합된 도시 JSON
   * @return 준비 중 안내 또는 완전성 검사를 통과한 공개 상세
   */
  private static JsonNode verifyPublishedFields(JsonNode detail) {
    if (!"PUBLIC".equals(detail.get("visibility").asString())) {
      return detail;
    }
    // DDL만으로는 게시 필수 항목과 출처의 완전성을 보장할 수 없음.
    // 게시 후 권리 문제로 모든 사진을 차단해도 본문과 안전정보를 유지함.
    for (String section : List.of("experiences", "visitPeriods", "arrival", "localTransport")) {
      require(!detail.get(section).isEmpty());
    }
    for (JsonNode photo : detail.get("photos")) {
      require(photo.get("altText").isString());
    }
    for (String section : List.of("experiences", "visitPeriods", "arrival", "localTransport", "considerations")) {
      for (JsonNode item : detail.get(section)) {
        verifyContent(item);
      }
    }
    verifySafety(detail.path("safety"));
    JsonNode country = detail.path("countrySafety");
    if (country.isObject()) verifySafety(country);
    return detail;
  }

  /**
   * 도시와 국가 안전정보에 게시 시각, 출처 및 적용 범위가 있는지 확인함.
   *
   * @param safety 공개 도시 또는 국가의 안전정보 본문
   */
  private static void verifySafety(JsonNode safety) {
    require(safety.isObject() && safety.path("publishedAt").isString());
    for (JsonNode item : safety.get("items")) {
      verifyContent(item);
      for (String field : List.of("scopeType", "originalScopeText", "cityCoverage", "cityScopeNote")) {
        require(item.get(field).isString());
      }
    }
  }

  /**
   * 콘텐츠의 제목과 본문이 문자열이고 연결된 출처가 하나 이상인지 검사함.
   *
   * @param item 출처가 연결된 일반 콘텐츠 또는 안전 항목
   */
  private static void verifyContent(JsonNode item) {
    require(item.get("title").isString() && item.get("body").isString());
    require(item.get("sources").isArray() && !item.get("sources").isEmpty());
  }

  /**
   * 불완전한 게시 데이터를 사용자에게 반환하지 않도록 조회를 중단함.
   *
   * @param complete 게시 데이터가 해당 검증 조건을 충족하는지 여부
   * @throws ApiException 필요한 공개 정보가 누락된 경우
   */
  private static void require(boolean complete) {
    if (!complete) {
      throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "도시 정보를 조회할 수 없어요.");
    }
  }
}
