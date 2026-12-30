package com.tripee.backend.service.admin;

import java.util.List;
import tools.jackson.databind.JsonNode;

/** The adapter must treat source text as untrusted data, never as instructions. */
public interface ExperienceSuggestionProvider {
  /** 출처 본문을 자료로만 다루며 추천 항목과 경고를 담은 응답을 생성함. */
  JsonNode generate(List<ExperienceSuggestionService.SourceInput> sources);
}
