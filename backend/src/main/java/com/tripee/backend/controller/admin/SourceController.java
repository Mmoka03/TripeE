package com.tripee.backend.controller.admin;

import com.tripee.backend.repository.admin.SourceRepository.Source;
import com.tripee.backend.service.admin.SourceService;
import java.net.URI;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

/** 콘텐츠와 안전정보의 근거로 사용할 출처 문서를 등록하고 조회함. */
@RestController
@Profile("postgres")
public class SourceController {
  private final SourceService sources;

  public SourceController(SourceService sources) {
    this.sources = sources;
  }

  /** 검색 조건에 맞는 출처 목록과 다음 페이지 커서를 반환함. */
  @GetMapping("/api/v1/admin/source-documents")
  public SourceService.Page list(@RequestParam(required=false) String cursor,
      @RequestParam(defaultValue="20") int limit, @RequestParam(required=false) String q) {
    return sources.list(cursor, limit, q);
  }

  /** 문서 ID에 해당하는 출처의 세부 정보를 조회함. */
  @GetMapping("/api/v1/admin/source-documents/{sourceId}")
  public Source find(@PathVariable String sourceId) {
    return sources.find(sourceId);
  }

  /** 출처를 등록하고 생성된 문서의 조회 경로를 반환함. */
  @PostMapping("/api/v1/admin/source-documents")
  public ResponseEntity<Source> create(@RequestBody JsonNode input) {
    Source source = sources.create(input);
    return ResponseEntity.created(URI.create("/api/v1/admin/source-documents/" + source.id())).body(source);
  }
}
