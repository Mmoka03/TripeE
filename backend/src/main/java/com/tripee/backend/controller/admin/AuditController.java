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

  public AuditController(AuditService audit) {
    this.audit = audit;
  }

  /** 도시 참조 ID와 커서로 감사 이력 목록을 조회함. */
  @GetMapping("/api/v1/admin/audit-events")
  public AuditService.Page list(@RequestParam(required=false) String cityRefId,
      @RequestParam(required=false) String cursor, @RequestParam(defaultValue="20") int limit) {
    return audit.list(cityRefId, cursor, limit);
  }

  /** 감사 이력 한 건의 변경 전후 데이터를 조회함. */
  @GetMapping("/api/v1/admin/audit-events/{eventId}")
  public JsonNode find(@PathVariable String eventId) {
    return audit.find(eventId);
  }

  /** 도시와 게시 버전을 지정해 해당 시점의 게시 내용을 조회함. */
  @GetMapping("/api/v1/admin/cities/{cityId}/revisions/{revisionId}")
  public JsonNode historicalPublication(@PathVariable String cityId, @PathVariable String revisionId) {
    return audit.historicalPublication(cityId, revisionId);
  }
}
