package com.tripee.backend.controller.admin;

import com.tripee.backend.service.admin.AuditService;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

/** 관리자 작업 이력과 당시 게시된 내용을 조회할 수 있는 API를 제공함. */
@RestController
@Profile("postgres")
public class AuditController {
  private final AuditService audit;

  /**
   * 감사 이벤트에서 당시 게시 내용을 추적할 수 있도록 이력 조회를 연결함.
   *
   * @param audit 감사 이벤트와 과거 게시본을 조회하는 서비스
   */
  public AuditController(AuditService audit) {
    this.audit = audit;
  }

  /**
   * 게시나 삭제 요청의 결과가 불분명할 때 관리자 작업 이력을 찾아 실제 반영 여부를 확인함.
   * 삭제된 도시도 기존 ID를 {@code cityRefId}로 지정해 검색할 수 있으며, 상세 조회에는 이력 ID를 사용함.
   *
   * @param cityRefId 삭제된 도시도 지정할 수 있는 도시 참조 ID. 생략하면 전체 이력
   * @param cursor 직전 응답의 {@code nextCursor}. 첫 페이지는 생략
   * @param limit 페이지당 1~100건, 기본값 20건
   * @return 작업자·동작·발생 시각을 담은 요약 목록과 다음 커서
   * @see "docs/backend/openapi-v1.json · listAuditEvents"
   */
  @GetMapping("/api/v1/admin/audit-events")
  public AuditService.Page list(@RequestParam(required=false) String cityRefId,
      @RequestParam(required=false) String cursor, @RequestParam(defaultValue="20") int limit) {
    return audit.list(cityRefId, cursor, limit);
  }

  /**
   * 관리자 작업 한 건의 변경 전후를 대조하기 위해 해당 시점에 기록된 데이터를 조회함.
   * 도시를 삭제한 뒤에도 당시 작업자가 남긴 변경 내역을 확인할 수 있음.
   *
   * @param eventId 이력 목록에서 선택한 감사 이벤트 ID
   * @return 작업자와 동작, 스냅샷 형식 버전 및 당시 기록된 변경 전후 데이터
   * @see "docs/backend/openapi-v1.json · getAuditEvent"
   */
  @GetMapping("/api/v1/admin/audit-events/{eventId}")
  public JsonNode find(@PathVariable String eventId) {
    return audit.find(eventId);
  }

  /**
   * 일반 콘텐츠를 게시한 시점의 본문과 당시 함께 공개한 안전정보를 조회함.
   * 이미 삭제된 도시는 도시별 게시 경로 대신 감사 이력에서 변경 내역을 확인함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param revisionId 해당 도시에 속한 일반 게시 버전 ID
   * @return 게시 시각·게시자와 해당 게시 당시의 스냅샷
   * @see "docs/backend/openapi-v1.json · getHistoricalPublication"
   */
  @GetMapping("/api/v1/admin/cities/{cityId}/revisions/{revisionId}")
  public JsonNode historicalPublication(@PathVariable String cityId, @PathVariable String revisionId) {
    return audit.historicalPublication(cityId, revisionId);
  }
}
