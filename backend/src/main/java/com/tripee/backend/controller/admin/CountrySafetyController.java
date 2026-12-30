package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.CountrySafetyService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 일본 국가 단위의 안전정보를 도시별 안전정보와 독립적으로 조회하고 게시함. */
@RestController
@Profile("postgres")
@RequestMapping("/api/v1/admin/countries/JP/safety")
public class CountrySafetyController {
  private final CountrySafetyService service;

  /**
   * 전국 공지 요청을 개별 도시의 안전정보와 분리해 처리하도록 구성함.
   *
   * @param service 일본 전국 공지의 게시 및 이력 조회 서비스
   */
  public CountrySafetyController(CountrySafetyService service) {
    this.service = service;
  }

  /**
   * 일본의 여러 도시에 공통으로 적용할 전국 공지와 다음 게시에 사용할 국가 단위 ETag를 조회함.
   *
   * @return 일본 전국 공지와 국가 단위 ETag. 최초 게시 전에는 버전 ID가 {@code null}
   * @see "docs/backend/openapi-v1.json · getJapanSafety"
   */
  @GetMapping
  public ResponseEntity<JsonNode> current() {
    return response(service.current());
  }

  /**
   * 특정 시점의 전국 공지 내용을 확인하기 위해 일본에 속하는 게시 완료 버전을 ID로 조회함.
   *
   * @param revisionId 일본 전국 공지의 게시 버전 ID
   * @return 해당 버전의 검토 상태, 항목, 게시자와 기준 버전 ID
   * @see "docs/backend/openapi-v1.json · getJapanSafetyRevision"
   */
  @GetMapping("/revisions/{revisionId}")
  public JsonNode revision(@PathVariable long revisionId) {
    return service.revision(revisionId);
  }

  /**
   * 일본의 공개 도시마다 같은 공지를 따로 게시하지 않도록 전국 공지를 한 번에 갱신함.
   * 전국과 도시 전체에 해당하는 항목만 허용하며 공개 도시 상세의 {@code countrySafety}로 제공함.
   *
   * @param ifMatch 일본 전국 공지 조회에서 받은 ETag를 담은 {@code If-Match}
   * @param input 전국에 적용할 검토 상태와 안전정보 항목 전체
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 작업 시점의 로그인 세션을 확인할 요청
   * @return 게시한 전국 공지와 다음 수정의 기준이 되는 새 ETag
   * @see "docs/backend/openapi-v1.json · publishJapanSafety"
   */
  @PutMapping
  public ResponseEntity<JsonNode> publish(@RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode input, Authentication authentication, HttpServletRequest request) {
    return response(service.publish(Long.parseLong(authentication.getName()), request.getSession(false), ifMatch, input));
  }

  /**
   * 전국 공지 조회와 게시에서 같은 형식으로 버전을 전달함.
   *
   * @param result JP 공지와 해당 공지의 독립적인 버전
   * @return 전국 공지 본문과 ETag가 같은 버전을 가리키는 200 응답
   */
  private static ResponseEntity<JsonNode> response(Versioned<JsonNode> result) {
    return ResponseEntity.ok().eTag(result.version()).body(result.value());
  }
}
