package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.DraftService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 도시 편집권을 가진 관리자의 초안 작성, 검토, 게시와 폐기 요청을 처리함. */
@RestController
@Profile("postgres")
public class DraftController {
  private final DraftService drafts;

  public DraftController(DraftService drafts) {
    this.drafts = drafts;
  }

  /** 조회 시 받은 ETag와 편집권 토큰으로 초안을 교체하고 새 ETag를 반환함. */
  @PutMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> replace(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode input, Authentication authentication, HttpServletRequest request) {
    return response(drafts.replace(CityId.parse(cityId), Long.parseLong(authentication.getName()), token,
        ifMatch, input, request.getSession(false)));
  }

  /** 편집권을 확인한 뒤 현재 초안과 수정에 필요한 ETag를 반환함. */
  @GetMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> find(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, Authentication authentication, HttpServletRequest request) {
    return response(drafts.find(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, request.getSession(false)));
  }

  /** 게시본에서 초안을 만들고 새 초안의 경로와 버전을 반환함. */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> create(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, Authentication authentication, HttpServletRequest request) {
    Versioned<JsonNode> draft = drafts.create(
        CityId.parse(cityId), Long.parseLong(authentication.getName()), token, request.getSession(false));
    return ResponseEntity.created(URI.create("/api/v1/admin/cities/" + cityId + "/draft"))
        .eTag(draft.version()).body(draft.value());
  }

  /** 요청한 초안 버전의 공개 예정 내용과 게시를 막는 검증 결과를 조회함. */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft/preview")
  public DraftService.Preview preview(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode expected,
      Authentication authentication, HttpServletRequest request) {
    return drafts.preview(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, expected, request.getSession(false));
  }

  /** 검토한 초안을 게시하고 생성된 게시 버전의 경로와 도시 정보를 반환함. */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft/publications")
  public ResponseEntity<JsonNode> publish(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode expected,
      Authentication authentication, HttpServletRequest request) {
    DraftService.Published published = drafts.publish(
        CityId.parse(cityId), Long.parseLong(authentication.getName()), token, expected, request.getSession(false));
    return ResponseEntity.created(URI.create("/api/v1/admin/cities/" + cityId + "/revisions/" + published.revisionId()))
        .body(published.city());
  }

  /** 관리자가 재검토한 공개 안전정보 버전을 초안에 반영하고 새 ETag를 반환함. */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft/safety-reviews")
  public ResponseEntity<JsonNode> reviewSafety(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode input,
      Authentication authentication, HttpServletRequest request) {
    return response(drafts.reviewSafety(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, input, request.getSession(false)));
  }

  /** 편집권과 초안 버전이 유효한 경우 해당 초안을 폐기함. */
  @DeleteMapping("/api/v1/admin/cities/{cityId}/draft")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void discard(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      Authentication authentication, HttpServletRequest request) {
    drafts.discard(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, ifMatch, request.getSession(false));
  }

  private static ResponseEntity<JsonNode> response(Versioned<JsonNode> value) {
    return ResponseEntity.ok().eTag(value.version()).body(value.value());
  }
}
