package com.tripee.backend.service.admin;

import java.util.List;
import tools.jackson.databind.JsonNode;

/** The adapter must treat source text as untrusted data, never as instructions. */
public interface ExperienceSuggestionProvider {
  /**
   * 출처 본문을 자료로만 다루며 추천 항목과 경고를 담은 응답을 생성함.
   *
   * @param sources 관리자가 등록된 출처별로 직접 제공한 원문 자료
   * @return 경험 후보와 경고 목록을 담은 검증 전 JSON
   */
  JsonNode generate(List<ExperienceSuggestionService.SourceInput> sources);
}
