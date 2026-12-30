package com.tripee.backend.repository.admin;

import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/** 관리자 작업별 감사 이력과 도시 게시 시점의 기록을 조회함. */
public interface AuditRepository {
  /** 감사 이벤트 ID로 작업자와 변경 전후 데이터를 조회함. */
  Optional<JsonNode> find(long id);
  /** 도시와 페이지 기준 ID를 선택적으로 지정해 최근 감사 이력부터 조회함. */
  List<JsonNode> list(Long cityId, Long before, int fetchLimit);
  /** 지정한 도시 리비전의 게시 당시 내용과 게시자 정보를 조회함. */
  Optional<JsonNode> historicalPublication(long cityId, long revisionId);
}
