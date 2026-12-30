package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import java.net.URI;
import java.util.Set;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/** 사진의 출처와 사용 조건을 표현하고 출처 유형에 따라 필요한 권리 정보를 검증함. */
public record PhotoRights(String sourceKind, String workTitle, String sourceUrl, String creatorName,
                          String licenseName, String licenseUrl, String usageNote) {
  private static final Set<String> FIELDS = Set.of("sourceKind", "workTitle", "sourceUrl", "creatorName",
      "licenseName", "licenseUrl", "usageNote", "rightsConfirmed");
  private static final Set<String> BY_VERSIONS = Set.of("1.0", "2.0", "2.5", "3.0", "4.0");

  /** 관리자의 명시적 권리 확인과 입력 필드를 검사하고 정리한 권리 정보에 출처별 규칙을 적용함. */
  public static PhotoRights verified(JsonNode data) {
    if (data == null || !data.isObject() || !FIELDS.containsAll(data.propertyNames())
        || !data.path("rightsConfirmed").isBoolean() || !data.path("rightsConfirmed").asBoolean()) throw invalid();
    if (data.hasNonNull("sourceUrl") && (!data.get("sourceUrl").isString() || !HttpUrl.isValid(data.get("sourceUrl").asString())))
      throw ApiException.validation("/metadata/sourceUrl", "사진 출처 URL을 확인해 주세요.");
    if (data.path("licenseName").isNull() && data.path("usageNote").isNull())
      throw ApiException.validation("/metadata/usageNote", "사진 이용 조건을 입력해 주세요.");
    var rights = new PhotoRights(text(data, "sourceKind", 12), text(data, "workTitle", 500),
        text(data, "sourceUrl", 4096), text(data, "creatorName", 200), text(data, "licenseName", 200),
        text(data, "licenseUrl", 4096), text(data, "usageNote", 2000));
    rights.validate();
    return rights;
  }

  /** 직접 촬영에는 촬영자와 이용 근거를 요구하고 CC0 및 CC BY에는 라이선스의 공식 URL을 대조함. */
  private void validate() {
    if ("SELF".equals(sourceKind)) {
      if (creatorName == null || usageNote == null || sourceUrl != null || licenseName != null
          || licenseUrl != null) throw invalid();
      return;
    }
    if (sourceUrl == null || licenseName == null) throw invalid();
    try {
      URI uri = URI.create(sourceUrl);
      if (uri.getHost() == null || uri.getUserInfo() != null
          || !Set.of("http", "https").contains(uri.getScheme())) throw invalid();
    } catch (IllegalArgumentException badUrl) {
      throw invalid();
    }
    if ("CC0".equals(sourceKind)) {
      if (!"CC0 1.0".equals(licenseName)
          || !"https://creativecommons.org/publicdomain/zero/1.0/".equals(licenseUrl)) throw invalid();
    } else if ("CC_BY".equals(sourceKind) && creatorName != null && licenseName.startsWith("CC BY ")) {
      String version = licenseName.substring(6);
      if (!BY_VERSIONS.contains(version)
          || !("https://creativecommons.org/licenses/by/" + version + "/").equals(licenseUrl)) throw invalid();
    } else {
      throw invalid();
    }
  }

  /** 정정 요청은 저작자 이름 한 필드만 허용함. */
  static String correction(JsonNode data) {
    if (data == null || !data.isObject() || data.size() != 1 || !data.path("creatorName").isString()) throw invalid();
    return text(data, "creatorName", 200);
  }

  /** 앞뒤 공백을 제거하고 빈 문자열, 널 문자와 허용 길이를 넘은 문구를 거부함. */
  private static String text(JsonNode data, String field, int max) {
    JsonNode node = data.get(field);
    if (node == null && field.equals("workTitle")) return null;
    if (node == null || !node.isNull() && !node.isString()) throw invalid();
    if (node.isNull()) return null;
    String value = node.asString().strip();
    if (value.isBlank() || value.indexOf(0) >= 0 || value.codePointCount(0, value.length()) > max) throw invalid();
    return value;
  }

  static ApiException invalid() {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "사진의 출처와 권리 정보를 확인해 주세요.");
  }
}
