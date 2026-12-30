package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.SafetyService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 일반 콘텐츠 초안과 별도로 도시 안전정보를 조회하고 게시함. */
@RestController
@Profile("postgres")
public class SafetyController {
  private final SafetyService safety;

  /**
   * 도시 초안 전체를 게시하지 않고도 안전정보를 갱신할 수 있도록 구성함.
   *
   * @param safety 일반 콘텐츠와 분리해 공개 안전정보를 조회하고 게시하는 서비스
   */
  public SafetyController(SafetyService safety) {
    this.safety = safety;
  }

  /**
   * 안전정보를 독립 게시하거나 초안과의 충돌을 재검토할 때 기준이 될 현재 공개본을 조회함.
   * 일반 편집권 없이 조회할 수 있으며 최초 게시 전에도 빈 상태를 나타내는 ETag를 제공함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @return 현재 공개 안전정보와 ETag. 게시 전에는 버전 ID가 {@code null}이고 항목은 빈 배열
   * @see "docs/backend/openapi-v1.json · getCurrentSafety"
   */
  @GetMapping("/api/v1/admin/cities/{cityId}/safety")
  public ResponseEntity<JsonNode> current(@PathVariable String cityId) {
    return response(safety.current(CityId.parse(cityId)));
  }

  /**
   * 다른 관리자가 일반 콘텐츠를 편집하는 동안에도 편집권 없이 긴급한 안전정보를 독립 게시함.
   * 안전정보 ETag가 오래됐으면 412 {@code SAFETY_VERSION_MISMATCH}를 반환하므로 입력을 보존하고 최신 내용과 다시 대조해야 함.
   * 일반 초안과 도시의 공개 상태는 유지함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param ifMatch 현재 공개 안전정보 조회에서 받은 ETag를 담은 {@code If-Match}
   * @param input 공개할 검토 상태와 전체 안전 항목 및 출처
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 작업 시점의 로그인 세션을 확인할 요청
   * @return 검증을 마친 새 안전 게시본과 해당 버전의 ETag 헤더
   * @see "docs/backend/openapi-v1.json · publishSafety"
   */
  @PutMapping("/api/v1/admin/cities/{cityId}/safety")
  public ResponseEntity<JsonNode> publish(@PathVariable String cityId,
      @RequestHeader(value="If-Match", required=false) String ifMatch, @RequestBody JsonNode input,
      Authentication authentication, HttpServletRequest request) {
    return response(safety.publish(CityId.parse(cityId), Long.parseLong(authentication.getName()), ifMatch, input, request.getSession(false)));
  }

  /**
   * 최초 게시 전과 게시 후 모두 같은 형식으로 조건부 요청의 기준을 제공함.
   *
   * @param value 도시 안전정보와 해당 공개 버전
   * @return 안전정보를 본문에, 버전을 ETag 헤더에 담은 200 응답
   */
  private static ResponseEntity<JsonNode> response(Versioned<JsonNode> value) {
    return ResponseEntity.ok().eTag(value.version()).body(value.value());
  }
}
