package com.tripee.backend.common.exception;

import org.springframework.http.HttpStatus;

/** 공개 조회 API가 처리할 수 없는 검색 조건을 400 오류로 전달함. */
public final class InvalidQueryException extends ApiException {
  public InvalidQueryException(String detail) {
    super(HttpStatus.BAD_REQUEST, "INVALID_QUERY", detail);
  }
}
