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

  public CountrySafetyController(CountrySafetyService service) {
    this.service = service;
  }

  /** 현재 안전정보와 다음 게시 요청에 사용할 ETag를 반환함. */
  @GetMapping
  public ResponseEntity<JsonNode> current() {
    return response(service.current());
  }

  /** 지정한 버전의 국가 안전정보를 조회함. */
  @GetMapping("/revisions/{revisionId}")
  public JsonNode revision(@PathVariable long revisionId) {
    return service.revision(revisionId);
  }

  /** 관리자가 확인한 버전과 현재 공개본을 대조한 뒤 새 안전정보를 게시함. */
  @PutMapping
  public ResponseEntity<JsonNode> publish(@RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode input, Authentication authentication, HttpServletRequest request) {
    return response(service.publish(Long.parseLong(authentication.getName()), request.getSession(false), ifMatch, input));
  }

  private static ResponseEntity<JsonNode> response(Versioned<JsonNode> result) {
    return ResponseEntity.ok().eTag(result.version()).body(result.value());
  }
}
