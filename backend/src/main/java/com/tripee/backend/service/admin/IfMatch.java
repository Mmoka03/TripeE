package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;

final class IfMatch {
  private IfMatch() {}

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
