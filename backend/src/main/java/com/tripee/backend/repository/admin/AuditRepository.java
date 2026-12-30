package com.tripee.backend.repository.admin;

import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/** 관리자 작업별 감사 이력과 도시 게시 시점의 기록을 조회함. */
public interface AuditRepository {
  /**
   * 감사 이벤트 ID로 작업자와 변경 전후 데이터를 조회함.
   *
   * @param id 도시 관리 또는 게시 작업의 감사 이벤트 ID
   * @return 변경 전후 스냅샷을 포함한 이력. 일치하는 이벤트가 없으면 빈 결과
   */
  Optional<JsonNode> find(long id);
  /**
   * 도시와 페이지 기준 ID를 선택적으로 지정해 최근 감사 이력부터 조회함.
   *
   * @param cityId 삭제된 도시도 검색 가능한 도시 참조 ID. 전체 조회 시 {@code null}
   * @param before 조회할 이벤트 ID의 배타적 상한. 첫 페이지는 {@code null}
   * @param fetchLimit 다음 페이지 확인용 여분을 포함한 최대 조회 건수
   * @return 이벤트 ID 내림차순의 이력 요약 목록. 변경 전후 본문은 제외함
   */
  List<JsonNode> list(Long cityId, Long before, int fetchLimit);
  /**
   * 지정한 도시 리비전의 게시 당시 내용과 게시자 정보를 조회함.
   *
   * @param cityId 대상 도시 ID
   * @param revisionId 과거에 게시한 일반 리비전 ID
   * @return 게시 시점의 스냅샷과 게시자. 도시나 해당 게시 기록이 없으면 빈 결과
   */
  Optional<JsonNode> historicalPublication(long cityId, long revisionId);
}
