package com.tripee.backend.service.admin;

import java.util.Base64;
import tools.jackson.databind.ObjectMapper;

/** 커서의 전송 형식만 변환함. 검색 조건과의 일치 여부는 각 목록 서비스에서 확인함. */
final class CursorCodec {
  private final ObjectMapper json;

  CursorCodec(ObjectMapper json) {
    this.json = json;
  }

  /** 커서의 JSON 표현을 URL에 넣을 수 있는 패딩 없는 Base64 문자열로 변환함. */
  String encode(Object cursor) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(cursor));
  }

  /** 전송된 커서를 목록별 타입으로 복원함. */
  <T> T decode(String token, Class<T> type) {
    return json.readValue(Base64.getUrlDecoder().decode(token), type);
  }
}
