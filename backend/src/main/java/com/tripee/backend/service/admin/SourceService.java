package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.SourceRepository.Source;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** 콘텐츠와 안전정보에서 공통으로 참조할 출처 문서의 등록 및 조회 계약을 정의함. */
public interface SourceService {
  /**
   * 출처 문서의 기본 정보와 발행 정보를 검증해 등록함.
   *
   * @param input 주소, 제목, 발행처와 선택적 분류·발행 시각을 포함한 요청
   * @return 내용별 근거 연결에 사용할 식별자가 부여된 출처 문서
   */
  Source create(JsonNode input);
  /**
   * 문서 식별자에 해당하는 출처를 조회함.
   *
   * @param id 등록된 출처의 문자열 ID
   * @return 문서 등록 시 저장한 주소, 제목 및 발행 정보
   */
  Source find(String id);
  /**
   * 같은 검색어의 다음 결과를 이어서 조회할 수 있는 커서와 문서 목록을 반환함.
   *
   * @param cursor 이전 응답의 다음 페이지 커서, 최초 조회 시 {@code null}
   * @param limit 페이지당 결과 수로 1~100까지 허용함
   * @param query 선택 검색어로 최대 100자까지 허용함
   * @return 출처 목록과 다음 페이지가 있을 때만 발급되는 커서
   */
  Page list(String cursor, int limit, String query);
  /**
   * 출처 목록의 조회 위치를 같은 검색 조건에 한정함.
   *
   * @param before 직전 페이지 마지막 항목의 ID로 다음 조회에서는 이 값을 제외함
   * @param query 앞뒤 공백을 제거한 검색어, 조건이 없으면 빈 문자열
   */
  record Cursor(long before, String query) {}
  /**
   * 출처 검색 결과와 후속 조회 정보를 함께 전달함.
   *
   * @param items 현재 페이지의 출처 문서, 일치하는 항목이 없으면 빈 목록
   * @param nextCursor 같은 조회 조건에서 사용할 다음 커서, 마지막 페이지이면 {@code null}
   */
  record Page(List<Source> items, String nextCursor) {}
}
