package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.SourceRepository.Source;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** 콘텐츠와 안전정보에서 공통으로 참조할 출처 문서의 등록 및 조회 계약을 정의함. */
public interface SourceService {
  /** 출처 문서의 기본 정보와 발행 정보를 검증해 등록함. */
  Source create(JsonNode input);
  /** 문서 식별자에 해당하는 출처를 조회함. */
  Source find(String id);
  /** 같은 검색어의 다음 결과를 이어서 조회할 수 있는 커서와 문서 목록을 반환함. */
  Page list(String cursor, int limit, String query);
  record Cursor(long before, String query) {}
  record Page(List<Source> items, String nextCursor) {}
}
