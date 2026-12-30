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

  /**
   * 초안 편집과 게시 요청에 같은 버전 확인 절차를 적용하도록 구성함.
   *
   * @param drafts 편집권과 초안 버전을 검사하고 저장·게시를 처리하는 서비스
   */
  public DraftController(DraftService drafts) {
    this.drafts = drafts;
  }

  /**
   * 사진·태그·콘텐츠를 함께 반영하기 위해 편집권과 초안 ETag를 확인하고 초안 전체를 한 번에 저장함.
   * 필수 배열을 생략하면 422를 반환하고 빈 배열을 보내면 해당 연결을 지움. 저장 후 받은 새 ETag를 다음 수정에 사용함.
   * 저장만으로 공개본이 변경되거나 편집권이 반납되지는 않음.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param ifMatch 마지막 초안 조회 또는 저장 응답의 ETag를 담은 {@code If-Match}
   * @param input 기본 정보, 태그·사진·콘텐츠 배열과 안전정보 편집 내용을 포함한 전체 초안
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 새 ID와 편집 버전이 반영된 저장 결과 및 다음 저장용 ETag
   * @see "docs/backend/openapi-v1.json · replaceDraft"
   */
  @PutMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> replace(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody JsonNode input, Authentication authentication, HttpServletRequest request) {
    return response(drafts.replace(CityId.parse(cityId), Long.parseLong(authentication.getName()), token,
        ifMatch, input, request.getSession(false)));
  }

  /**
   * 편집권을 얻은 관리자가 마지막으로 저장한 작업을 이어갈 수 있도록 초안과 저장용 ETag를 조회함.
   * 독립 게시로 달라질 수 있는 최신 안전정보는 별도로 조회함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 현재 초안의 전체 내용, 편집 버전 및 ETag 헤더
   * @see "docs/backend/openapi-v1.json · getDraft"
   */
  @GetMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> find(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, Authentication authentication, HttpServletRequest request) {
    return response(drafts.find(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, request.getSession(false)));
  }

  /**
   * 게시된 도시를 수정하거나 다시 공개할 때 기존 게시본을 유지하면서 편집할 사본을 만듦.
   * 이미 초안이 있으면 {@code DRAFT_ALREADY_EXISTS}로 생성을 거부하므로 기존 초안을 조회해 이어서 편집함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 201 응답. 복사된 초안과 ETag, 초안 조회 경로를 담은 {@code Location} 헤더
   * @see "docs/backend/openapi-v1.json · createDraft"
   */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft")
  public ResponseEntity<JsonNode> create(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, Authentication authentication, HttpServletRequest request) {
    Versioned<JsonNode> draft = drafts.create(
        CityId.parse(cityId), Long.parseLong(authentication.getName()), token, request.getSession(false));
    return ResponseEntity.created(URI.create("/api/v1/admin/cities/" + cityId + "/draft"))
        .eTag(draft.version()).body(draft.value());
  }

  /**
   * 게시 전에 관리자가 저장된 초안에서 보완할 항목과 적용될 안전정보를 확인함.
   * 게시 요건 미충족이나 안전정보 충돌은 200 응답의 {@code canPublish=false}와 {@code violations}로 안내함.
   * 확인하려는 초안 자체의 ID나 편집 버전이 달라졌다면 409를 반환함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param expected 확인 대상 초안의 {@code expectedRevisionId}와 {@code expectedEditVersion}
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 공개 예정 내용, 적용될 안전정보, 게시 가능 여부와 항목별 위반 사유
   * @see "docs/backend/openapi-v1.json · previewDraft"
   */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft/preview")
  public DraftService.Preview preview(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode expected,
      Authentication authentication, HttpServletRequest request) {
    return drafts.preview(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, expected, request.getSession(false));
  }

  /**
   * 검토를 마친 초안을 공개본으로 확정하고 게시 이력의 경로와 변경된 도시 정보를 반환함.
   * 안전정보를 수정하지 않으면 최신 공개 안전정보를 유지함. 안전 초안의 기준이 오래됐으면 {@code SAFETY_CHANGED}로 전체 게시를 중단함.
   * 미리보기 이후의 변경도 다시 검사하며 게시가 확정되면 편집권을 반납함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param expected 확인 대상 초안의 {@code expectedRevisionId}와 {@code expectedEditVersion}
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 201 응답. 게시 후 도시 정보와 해당 게시 이력의 {@code Location} 헤더
   * @see "docs/backend/openapi-v1.json · publishDraft"
   */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft/publications")
  public ResponseEntity<JsonNode> publish(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode expected,
      Authentication authentication, HttpServletRequest request) {
    DraftService.Published published = drafts.publish(
        CityId.parse(cityId), Long.parseLong(authentication.getName()), token, expected, request.getSession(false));
    return ResponseEntity.created(URI.create("/api/v1/admin/cities/" + cityId + "/revisions/" + published.revisionId()))
        .body(published.city());
  }

  /**
   * 담당자가 {@code SAFETY_CHANGED} 충돌을 해결하기 위해 최신 공개 안전정보와 대조한 내용을 초안에 반영함.
   * 검토한 공개 버전과 초안 버전이 모두 최신일 때만 일반 콘텐츠를 보존하면서 검토 기준을 갱신함.
   * 이 요청은 초안까지만 저장하므로 새 편집 버전으로 미리보기와 게시를 다시 진행해야 함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param input 초안 ID·편집 버전, 검토한 {@code reviewedPublicSafetyRevisionId} 및 수정한 {@code safety} 본문
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 검토 기준과 편집 버전을 갱신한 초안 및 새 ETag
   * @see "docs/backend/openapi-v1.json · reviewDraftSafety"
   */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft/safety-reviews")
  public ResponseEntity<JsonNode> reviewSafety(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode input,
      Authentication authentication, HttpServletRequest request) {
    return response(drafts.reviewSafety(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, input, request.getSession(false)));
  }

  /**
   * 작업 중인 변경을 포기할 때 버전이 일치하는 초안만 폐기하고 기존 게시본과 편집권은 유지함.
   * 게시본이 없는 준비 중 도시는 표시할 정보가 사라지므로 먼저 비공개로 전환해야 함.
   * 성공하면 본문 없이 HTTP 204를 반환함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param ifMatch 마지막 초안 조회 또는 저장 응답의 ETag를 담은 {@code If-Match}
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @see "docs/backend/openapi-v1.json · discardDraft"
   */
  @DeleteMapping("/api/v1/admin/cities/{cityId}/draft")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void discard(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      Authentication authentication, HttpServletRequest request) {
    drafts.discard(CityId.parse(cityId), Long.parseLong(authentication.getName()), token, ifMatch, request.getSession(false));
  }

  /**
   * 다음 저장이 방금 확인한 초안에만 적용되도록 본문과 ETag를 함께 전달함.
   *
   * @param value 조회 또는 저장 직후의 초안과 버전
   * @return 초안을 본문에, 버전을 ETag 헤더에 담은 200 응답
   */
  private static ResponseEntity<JsonNode> response(Versioned<JsonNode> value) {
    return ResponseEntity.ok().eTag(value.version()).body(value.value());
  }
}
