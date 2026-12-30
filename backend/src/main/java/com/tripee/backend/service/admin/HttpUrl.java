package com.tripee.backend.service.admin;

import java.net.URI;

/** 문서 및 사진 출처에 사용할 URL의 공통 형식 규칙을 제공함. */
final class HttpUrl {
  private HttpUrl() {}

  /** 길이 제한을 충족하고 호스트가 있는 HTTP 또는 HTTPS 주소인지 검사함. */
  static boolean isValid(String url) {
    try {
      URI uri = URI.create(url);
      return url.length() <= 4096 && uri.getHost() != null
          && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()));
    } catch (IllegalArgumentException malformed) {
      return false;
    }
  }
}
