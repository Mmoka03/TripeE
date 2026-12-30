package com.tripee.backend.service.admin;

import java.net.URI;

/** 문서 및 사진 출처에 사용할 URL의 공통 형식 규칙을 제공함. */
final class HttpUrl {
  /** 주소 검사를 상태 없이 호출하도록 인스턴스 생성을 제한함. */
  private HttpUrl() {}

  /**
   * 길이 제한을 충족하고 호스트가 있는 HTTP 또는 HTTPS 주소인지 검사함.
   *
   * @param url 검사할 null이 아닌 출처 주소
   * @return 호스트가 있고 길이가 4096 이하인 HTTP 또는 HTTPS 주소이면 {@code true}
   */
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
