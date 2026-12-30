package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.CityModels.City;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.AdminCityService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 도시 등록부터 공개 상태 변경과 삭제까지 관리자용 도시 API를 제공함. */
@RestController
@Profile("postgres")
public class AdminCityController {
  private final AdminCityService cities;

  /**
   * 관리자 요청을 도시 생성과 상태 변경을 담당하는 서비스에 연결함.
   *
   * @param cities 도시 등록과 상태 전환, 삭제를 처리하는 서비스
   */
  public AdminCityController(AdminCityService cities) {
    this.cities = cities;
  }

  /**
   * 새 도시를 지도에 노출하지 않고 준비할 수 있도록 비공개 도시와 첫 초안을 함께 생성함.
   * 생성한 도시의 편집권을 별도로 획득한 뒤 첫 초안을 열어 작업함.
   *
   * @param input 국가 ID와 초기 도시명·좌표·소개. 기본 정보는 필드를 포함하되 값은 {@code null} 가능
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @return 201 응답. 생성된 도시와 첫 초안 ID, 도시 관리 경로를 담은 {@code Location} 헤더
   * @see "docs/backend/openapi-v1.json · createCity"
   */
  @PostMapping("/api/v1/admin/cities")
  public ResponseEntity<AdminCityService.Created> create(@RequestBody JsonNode input, Authentication authentication) {
    AdminCityService.Created created = cities.create(input, Long.parseLong(authentication.getName()));
    return ResponseEntity.created(URI.create("/api/v1/admin/cities/" + created.city().id())).body(created);
  }

  /**
   * 관리자가 공개 전이거나 숨긴 도시까지 찾아 편집 대상을 선택할 수 있도록 검색어와 공개 상태로 목록을 조회함.
   * 다음 페이지 커서는 같은 검색어와 공개 상태에서만 사용할 수 있음.
   *
   * @param cursor 직전 응답의 {@code nextCursor}. 첫 페이지는 생략
   * @param limit 페이지당 1~100건, 기본값 20건
   * @param q 도시명 또는 국가명의 일부. 생략하면 검색어 제한 없음
   * @param visibility 공개 상태 필터. {@code HIDDEN}, {@code PREPARING}, {@code PUBLIC} 중 하나이며 생략 가능
   * @return 도시 관리 요약 목록과 다음 커서. 마지막 페이지의 커서는 {@code null}
   * @see "docs/backend/openapi-v1.json · listAdminCities"
   */
  @GetMapping("/api/v1/admin/cities")
  AdminCityService.Page list(@RequestParam(required = false) String cursor,
                             @RequestParam(required = false, defaultValue = "20") int limit,
                             @RequestParam(required = false) String q,
                             @RequestParam(required = false) String visibility) {
    return cities.list(cursor, limit, q, visibility);
  }

  /**
   * 편집을 시작하거나 삭제를 확정하기 전에 도시의 공개 상태와 현재 게시본·초안의 버전을 확인함.
   * 이 응답의 ETag는 도시 상태 변경과 삭제에 사용하며 초안 저장에는 초안 조회에서 받은 ETag를 사용함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @return 도시 관리 정보와 상태 변경·삭제에 사용할 ETag 헤더
   * @see "docs/backend/openapi-v1.json · getAdminCity"
   */
  @GetMapping("/api/v1/admin/cities/{cityId}")
  public ResponseEntity<City> find(@PathVariable String cityId) {
    return response(cities.find(cityId));
  }

  /**
   * 내용을 보존하면서 도시를 지도에서 숨기거나({@code HIDDEN}) 준비 중으로 표시함({@code PREPARING}).
   * 편집권과 도시 ETag가 필요하며, 다시 공개하려면 게시 조건을 재검증하는 초안 게시 절차를 거쳐야 함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param input 전환할 공개 상태
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param ifMatch 도시 관리 정보 조회에서 받은 ETag를 그대로 담은 {@code If-Match}
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 변경 후 도시 관리 정보와 최신 ETag
   * @see "docs/backend/openapi-v1.json · changeCityVisibility"
   */
  @PatchMapping("/api/v1/admin/cities/{cityId}")
  public ResponseEntity<City> changeVisibility(@PathVariable String cityId,
      @RequestBody Visibility input, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      Authentication authentication, HttpServletRequest request) {
    return response(cities.changeVisibility(cityId, input.visibility(), token, ifMatch,
        Long.parseLong(authentication.getName()), request.getSession(false)));
  }

  /**
   * 관리 상태 조회와 변경에서 동일한 형식으로 후속 요청의 기준을 전달함.
   *
   * @param value 같은 시점에 조회한 도시 정보와 버전
   * @return 도시를 본문에, 버전을 ETag 헤더에 담은 200 응답
   */
  private static ResponseEntity<City> response(Versioned<City> value) {
    return ResponseEntity.ok().eTag(value.version()).body(value.value());
  }

  /**
   * 도시 내용을 보존하면서 노출 범위만 바꾸는 요청임.
   *
   * @param visibility {@code HIDDEN} 또는 {@code PREPARING}. 공개 전환은 초안 게시로 처리
   */
  public record Visibility(String visibility) {}

  /**
   * 도시 데이터를 영구 삭제할 때 편집권과 최신 도시 ETag를 확인하고 삭제와 감사 기록을 함께 처리함.
   * 응답을 받지 못했다면 기존 도시 ID로 감사 이력을 조회해 삭제 여부를 확인할 수 있음.
   * 성공하면 본문 없이 HTTP 204를 반환함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param ifMatch 도시 관리 정보 조회에서 받은 ETag를 그대로 담은 {@code If-Match}
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @throws com.tripee.backend.common.exception.ApiException 편집권이 만료됐거나 확인한 도시 버전이 현재와 다를 때
   * @see "docs/backend/openapi-v1.json · deleteCity"
   */
  @DeleteMapping("/api/v1/admin/cities/{cityId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      Authentication authentication, HttpServletRequest request) {
    cities.delete(cityId, token, ifMatch, Long.parseLong(authentication.getName()), request.getSession(false));
  }
}
