package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.service.admin.ExperienceSuggestionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@Profile("postgres")
public class ExperienceSuggestionController {
  private final ExperienceSuggestionService suggestions;

  public ExperienceSuggestionController(ExperienceSuggestionService suggestions) {
    this.suggestions = suggestions;
  }

  @PostMapping("/api/v1/admin/cities/{cityId}/draft/experience-suggestions")
  public ExperienceSuggestionService.Response suggest(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, @RequestBody JsonNode input,
      Authentication authentication, HttpServletRequest request) {
    long id = CityId.parse(cityId);
    return suggestions.suggest(id, Long.parseLong(authentication.getName()), token, request.getSession(false), input);
  }
}
