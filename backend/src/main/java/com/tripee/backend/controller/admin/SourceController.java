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

  /**
   * 여러 콘텐츠에서 근거 문서를 재사용할 수 있도록 등록과 검색을 연결함.
   *
   * @param sources 공유할 출처 문서의 등록과 검색을 담당하는 서비스
   */
  public SourceController(SourceService sources) {
    this.sources = sources;
  }

  /**
   * 콘텐츠나 안전정보에 이미 등록한 출처를 재사용할 수 있도록 문서 목록을 검색함.
   * 저장된 메타데이터만 검색하며 외부 웹 페이지를 수집하지 않음.
   *
   * @param cursor 직전 응답의 {@code nextCursor}. 첫 페이지는 생략
   * @param limit 페이지당 1~100건, 기본값 20건
   * @param q 제목·주소·발행처에서 찾을 검색어. 생략하면 전체 대상
   * @return 등록된 출처의 메타데이터 목록과 다음 페이지 커서
   * @see "docs/backend/openapi-v1.json · listSourceDocuments"
   */
  @GetMapping("/api/v1/admin/source-documents")
  public SourceService.Page list(@RequestParam(required=false) String cursor,
      @RequestParam(defaultValue="20") int limit, @RequestParam(required=false) String q) {
    return sources.list(cursor, limit, q);
  }

  /**
   * 관리자가 근거로 연결할 문서를 대조할 수 있도록 등록 당시의 주소, 제목과 발행 정보를 조회함.
   *
   * @param sourceId 콘텐츠 또는 안전정보 항목이 참조하는 출처 문서 ID
   * @return 원문 주소, 제목, 발행처, 분류와 시각 정보가 포함된 문서
   * @see "docs/backend/openapi-v1.json · getSourceDocument"
   */
  @GetMapping("/api/v1/admin/source-documents/{sourceId}")
  public Source find(@PathVariable String sourceId) {
    return sources.find(sourceId);
  }

  /**
   * 여러 콘텐츠에서 같은 근거를 참조할 수 있도록 원문 주소와 발행 정보를 등록하고 문서 경로를 반환함.
   * 문서 등록만으로 개별 콘텐츠의 검토가 완료되지는 않으며 근거 확인은 항목별로 기록함.
   *
   * @param input 원문 URL·제목·발행처와 선택적인 발행처 유형, 매체 분류 및 원문 발행 시각
   * @return 201 응답. 등록된 출처 정보와 문서 조회 경로를 담은 {@code Location} 헤더
   * @see "docs/backend/openapi-v1.json · createSourceDocument"
   */
  @PostMapping("/api/v1/admin/source-documents")
  public ResponseEntity<Source> create(@RequestBody JsonNode input) {
    Source source = sources.create(input);
    return ResponseEntity.created(URI.create("/api/v1/admin/source-documents/" + source.id())).body(source);
  }
}
