package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import java.net.URI;
import java.util.Set;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/**
 * 사진의 출처와 사용 조건을 표현하고 출처 유형에 따라 필요한 권리 정보를 검증함.
 *
 * @param sourceKind 직접 촬영, CC0 또는 CC BY를 구분하는 출처 유형
 * @param workTitle 작품명, 기재하지 않으면 {@code null}
 * @param sourceUrl 외부 출처 주소, 직접 촬영 시 {@code null}
 * @param creatorName 저작자명, 직접 촬영 및 CC BY에서는 필수
 * @param licenseName 외부 라이선스 이름과 버전
 * @param licenseUrl 해당 라이선스의 공식 주소
 * @param usageNote 이용 근거 메모, 직접 촬영에서는 필수
 */
public record PhotoRights(String sourceKind, String workTitle, String sourceUrl, String creatorName,
                          String licenseName, String licenseUrl, String usageNote) {
  /** 권리 검수 요청에 허용하는 필드이며 확인 동의 여부는 입력 검증에만 사용함. */
  private static final Set<String> FIELDS = Set.of("sourceKind", "workTitle", "sourceUrl", "creatorName",
      "licenseName", "licenseUrl", "usageNote", "rightsConfirmed");
  /** CC BY 이름의 버전과 공식 이용 조건 주소를 대조할 때 허용하는 버전임. */
  private static final Set<String> BY_VERSIONS = Set.of("1.0", "2.0", "2.5", "3.0", "4.0");

  /**
   * 관리자의 명시적 권리 확인과 입력 필드를 검사하고 정리한 권리 정보에 출처별 규칙을 적용함.
   *
   * @param data 관리자가 권리 확인 여부를 명시한 사진 메타데이터
   * @return 출처별 요건과 문구 길이를 확인한 권리 정보
   * @throws ApiException 권리 확인 또는 출처별 필수 정보가 누락되거나 주소·라이선스 조합이 잘못된 경우
   */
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

  /**
   * 직접 촬영에는 촬영자와 이용 근거를 요구하고 CC0 및 CC BY에는 라이선스의 공식 URL을 대조함.
   *
   * @throws ApiException 출처 유형과 입력한 권리 정보가 서로 맞지 않는 경우
   */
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
      // 이름과 URL이 서로 다른 버전의 라이선스를 가리키지 않도록 같은 버전으로 주소를 대조함.
      String version = licenseName.substring(6);
      if (!BY_VERSIONS.contains(version)
          || !("https://creativecommons.org/licenses/by/" + version + "/").equals(licenseUrl)) throw invalid();
    } else {
      throw invalid();
    }
  }

  /**
   * 정정 요청은 저작자 이름 한 필드만 허용함.
   *
   * @param data 새 저작자 이름만 담은 정정 요청
   * @return 앞뒤 공백을 제거한 저작자 이름
   * @throws ApiException 다른 필드가 있거나 유효한 이름이 없는 경우
   */
  static String correction(JsonNode data) {
    if (data == null || !data.isObject() || data.size() != 1 || !data.path("creatorName").isString()) throw invalid();
    return text(data, "creatorName", 200);
  }

  /**
   * 앞뒤 공백을 제거하고 빈 문자열, 널 문자와 허용 길이를 넘은 문구를 거부함.
   *
   * @param data 권리 정보 또는 저작자 정정 요청
   * @param field 길이와 타입을 검사할 필드명
   * @param max 유니코드 코드 포인트 기준 최대 길이
   * @return 공백을 제거한 문자열, 명시적인 null 또는 생략한 작품명에는 {@code null}
   */
  private static String text(JsonNode data, String field, int max) {
    JsonNode node = data.get(field);
    if (node == null && field.equals("workTitle")) return null;
    if (node == null || !node.isNull() && !node.isString()) throw invalid();
    if (node.isNull()) return null;
    String value = node.asString().strip();
    if (value.isBlank() || value.indexOf(0) >= 0 || value.codePointCount(0, value.length()) > max) throw invalid();
    return value;
  }

  /**
   * 권리 정보 검증 실패를 하나의 오류로 전달함.
   *
   * @return 422 사진 권리 검증 오류
   */
  static ApiException invalid() {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "사진의 출처와 권리 정보를 확인해 주세요.");
  }
}
