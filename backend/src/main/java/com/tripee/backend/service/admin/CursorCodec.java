package com.tripee.backend.service.admin;

import java.util.Base64;
import tools.jackson.databind.ObjectMapper;

/** 커서의 전송 형식만 변환함. 검색 조건과의 일치 여부는 각 목록 서비스에서 확인함. */
final class CursorCodec {
  private final ObjectMapper json;

  CursorCodec(ObjectMapper json) {
    this.json = json;
  }

  String encode(Object cursor) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(cursor));
  }

  <T> T decode(String token, Class<T> type) {
    return json.readValue(Base64.getUrlDecoder().decode(token), type);
  }
}
