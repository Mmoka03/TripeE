package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;

/** 조건부 변경 요청의 {@code If-Match} 헤더 형식을 검증함. */
final class IfMatch {
  private IfMatch() {}

  /** 따옴표로 감싼 단일 강한 ETag를 요구하며 누락은 428, 형식 오류는 400으로 구분함. */
  static String requireStrong(String value) {
    if (value == null) {
      throw new ApiException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED", "If-Match가 필요합니다.");
    }
    if (!value.matches("\"[^\"\\r\\n]+\"")) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "If-Match 형식을 확인해 주세요.");
    }
    return value;
  }
}
