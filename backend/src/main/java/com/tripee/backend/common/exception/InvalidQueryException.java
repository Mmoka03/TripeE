package com.tripee.backend.common.exception;

import org.springframework.http.HttpStatus;

/** 공개 조회 API가 처리할 수 없는 검색 조건을 400 오류로 전달함. */
public final class InvalidQueryException extends ApiException {
  /**
   * 조회 조건 오류를 400 {@code INVALID_QUERY}로 통일함.
   *
   * @param detail 잘못된 조회 조건과 수정할 범위를 안내하는 문구
   */
  public InvalidQueryException(String detail) {
    super(HttpStatus.BAD_REQUEST, "INVALID_QUERY", detail);
  }
}
