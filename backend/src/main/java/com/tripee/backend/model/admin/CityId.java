package com.tripee.backend.model.admin;

import com.tripee.backend.common.exception.ApiException;
import org.springframework.http.HttpStatus;

/** 관리자 API에서 공유하는 도시 식별자 해석 규칙을 정의함. */
public final class CityId {
  /** 인스턴스 생성 없이 경로 ID의 해석 규칙만 공유함. */
  private CityId() {}

  /**
   * 선행 0이 없는 양의 정수를 도시 ID로 변환하고 범위를 벗어나면 요청 오류로 처리함.
   *
   * @param value 경로에서 받은 10진수 도시 ID 문자열
   * @return 저장소의 조회 키로 사용할 양의 정수
   * @throws ApiException 선행 0, 부호 등 허용하지 않는 표기가 있거나 정수 범위를 벗어난 경우
   */
  public static long parse(String value) {
    try {
      if (!value.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      return Long.parseLong(value);
    } catch (NumberFormatException invalid) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "도시 ID를 확인해 주세요.");
    }
  }
}
