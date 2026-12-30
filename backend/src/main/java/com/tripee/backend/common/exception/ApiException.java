package com.tripee.backend.common.exception;

import java.util.LinkedHashMap;
import org.springframework.http.HttpStatus;
import java.util.List;
import java.util.Map;

/** HTTP 상태와 서비스 오류 코드, 입력 항목별 위반 사유 및 충돌 정보를 전달함. */
public class ApiException extends RuntimeException {
  private final HttpStatus status;
  private final String code;
  private final List<Violation> violations;
  private final Map<String, String> context;

  public ApiException(HttpStatus status, String code, String detail) {
    this(status, code, detail, List.of());
  }

  public ApiException(HttpStatus status, String code, String detail, List<Violation> violations) {
    this(status, code, detail, violations, Map.of());
  }

  private ApiException(HttpStatus status, String code, String detail, List<Violation> violations,
                       Map<String, String> context) {
    super(detail);
    this.context = context;
    this.status = status;
    this.code = code;
    this.violations = List.copyOf(violations);
  }

  public HttpStatus status() {
    return status;
  }

  public String code() {
    return code;
  }

  public List<Violation> violations() {
    return violations;
  }

  public Map<String, String> context() {
    return context;
  }

  /** 초안이 참조한 안전정보와 현재 공개본의 ID를 담아 재검토가 필요한 충돌을 알림. */
  public static ApiException safetyChanged(String expectedId, String currentId, List<Violation> violations) {
    LinkedHashMap<String, String> versions = new LinkedHashMap<>();
    versions.put("expectedSafetyRevisionId", expectedId);
    versions.put("currentSafetyRevisionId", currentId);
    return new ApiException(HttpStatus.CONFLICT, "SAFETY_CHANGED", "공개 안전정보가 변경되어 재검토가 필요합니다.",
        violations, java.util.Collections.unmodifiableMap(versions));
  }

  /** 잘못된 입력의 JSON 경로와 사유를 422 응답에 포함할 위반 항목으로 만듦. */
  public static ApiException validation(String path, String message) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", message,
        List.of(new Violation(path, "INVALID_VALUE", message)));
  }

  /** 위반 경로에 상위 경로를 붙인 새 예외를 반환해 중첩된 안전정보의 위치와 원래 오류 정보를 유지함. */
  public ApiException withPathPrefix(String prefix) {
    return new ApiException(status, code, getMessage(), violations.stream()
        .map(v -> new Violation(prefix + v.path(), v.code(), v.message())).toList(), context);
  }
}
