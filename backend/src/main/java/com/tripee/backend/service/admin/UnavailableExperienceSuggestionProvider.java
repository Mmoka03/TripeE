package com.tripee.backend.service.admin;

import java.util.List;
import com.tripee.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/** 추천 제공자가 설정되지 않은 환경에서 외부 호출 실패를 명시적으로 알림. */
public class UnavailableExperienceSuggestionProvider implements ExperienceSuggestionProvider {
  /** 외부 요청 없이 {@code AI_UPSTREAM_ERROR}를 반환해 제공자 미설정을 알림. */
  @Override
  public JsonNode generate(List<ExperienceSuggestionService.SourceInput> sources) {
    throw new ApiException(HttpStatus.BAD_GATEWAY, "AI_UPSTREAM_ERROR", "AI 제공자가 아직 설정되지 않았습니다.");
  }
}
