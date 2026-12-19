package com.tripee.backend.service.admin;

import java.net.URI;

final class HttpUrl {
  private HttpUrl() {}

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
