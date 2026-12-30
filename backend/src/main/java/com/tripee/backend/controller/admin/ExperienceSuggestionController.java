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

  public ExperienceSuggestionController(ExperienceSuggestionService suggestions) {
    this.suggestions = suggestions;
  }

  /** 로그인한 관리자의 편집권과 추천 입력을 서비스에 전달함. */
  @PostMapping("/api/v1/admin/cities/{cityId}/draft/experience-suggestions")
  public ExperienceSuggestionService.Response suggest(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode input,
      Authentication authentication, HttpServletRequest request) {
    long id = CityId.parse(cityId);
    return suggestions.suggest(id, Long.parseLong(authentication.getName()), token, request.getSession(false), input);
  }
}
