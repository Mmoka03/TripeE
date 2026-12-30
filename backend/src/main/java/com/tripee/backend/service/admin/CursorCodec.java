package com.tripee.backend.service.admin;

import java.util.Base64;
import tools.jackson.databind.ObjectMapper;

/** 커서의 전송 형식만 변환함. 검색 조건과의 일치 여부는 각 목록 서비스에서 확인함. */
final class CursorCodec {
  private final ObjectMapper json;

  /**
   * 모든 목록에서 같은 JSON 변환 규칙으로 커서를 처리함.
   *
   * @param json 커서 객체를 읽고 쓸 매퍼
   */
  CursorCodec(ObjectMapper json) {
    this.json = json;
  }

  /**
   * 커서의 JSON 표현을 URL에 넣을 수 있는 패딩 없는 Base64 문자열로 변환함.
   *
   * @param cursor 마지막 항목 ID와 현재 검색 조건을 담은 커서 객체
   * @return 조회 매개변수에 넣을 수 있는 URL 안전 Base64 문자열
   */
  String encode(Object cursor) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(cursor));
  }

  /**
   * 전송된 커서를 목록별 타입으로 복원함.
   *
   * @param <T> 커서 값을 복원할 자료형
   * @param token 클라이언트가 전달한 커서 문자열
   * @param type 목록 종류에 대응하는 커서 클래스
   * @return 복원한 커서 객체로 검색 조건과의 일치 여부는 호출자가 검사함
   * @throws IllegalArgumentException 토큰이 유효한 URL 안전 Base64 형식이 아닌 경우
   */
  <T> T decode(String token, Class<T> type) {
    return json.readValue(Base64.getUrlDecoder().decode(token), type);
  }
}
