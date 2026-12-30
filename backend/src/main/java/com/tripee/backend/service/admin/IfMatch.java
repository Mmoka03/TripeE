package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;

/** 조건부 변경 요청의 {@code If-Match} 헤더 형식을 검증함. */
final class IfMatch {
  /** 헤더 형식 검사에 인스턴스 상태가 필요하지 않아 생성을 제한함. */
  private IfMatch() {}

  /**
   * 따옴표로 감싼 단일 강한 ETag를 요구하며 누락은 428, 형식 오류는 400으로 구분함.
   *
   * @param value 요청에서 받은 헤더 원문, 누락 시 {@code null}
   * @return 큰따옴표를 유지한 단일 강한 ETag
   * @throws ApiException 헤더를 생략하거나 약한 ETag, 여러 값 등 허용하지 않는 형식을 보낸 경우
   */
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
