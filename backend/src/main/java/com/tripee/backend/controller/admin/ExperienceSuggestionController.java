package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.service.admin.ExperienceSuggestionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

/** 관리자가 요청에 담은 출처 자료를 바탕으로 대표 경험 후보를 추천함. */
@RestController
@Profile("postgres")
public class ExperienceSuggestionController {
  private final ExperienceSuggestionService suggestions;

  /**
   * 추천 요청을 초안 저장과 분리해 관리자가 결과를 먼저 검토할 수 있게 함.
   *
   * @param suggestions 자료 검증부터 외부 추천 결과 검사까지 담당하는 서비스
   */
  public ExperienceSuggestionController(ExperienceSuggestionService suggestions) {
    this.suggestions = suggestions;
  }

  /**
   * 관리자가 등록한 출처 ID와 직접 입력한 자료 본문을 바탕으로 검토할 대표 경험 후보를 요청함.
   * 추천 결과는 초안에 자동 저장되지 않음. 채택할 항목은 현재 초안 버전을 다시 확인한 뒤 초안 저장 요청에 포함함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param input 기준 초안 ID와 편집 버전, 등록한 출처 ID와 본문을 담은 자료 1~5건
   * @param authentication 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 기준 초안 버전, 검토 전 후보 최대 5개, 경고 목록과 {@code persisted=false}
   * @see "docs/backend/openapi-v1.json · suggestExperiences"
   */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft/experience-suggestions")
  public ExperienceSuggestionService.Response suggest(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode input,
      Authentication authentication, HttpServletRequest request) {
    long id = CityId.parse(cityId);
    return suggestions.suggest(id, Long.parseLong(authentication.getName()), token, request.getSession(false), input);
  }
}
