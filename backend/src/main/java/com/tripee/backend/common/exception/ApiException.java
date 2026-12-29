package com.tripee.backend.common.exception;

import java.util.LinkedHashMap;
import org.springframework.http.HttpStatus;
import java.util.List;
import java.util.Map;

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

  public static ApiException safetyChanged(String expectedId, String currentId, List<Violation> violations) {
    LinkedHashMap<String, String> versions = new LinkedHashMap<>();
    versions.put("expectedSafetyRevisionId", expectedId);
    versions.put("currentSafetyRevisionId", currentId);
    return new ApiException(HttpStatus.CONFLICT, "SAFETY_CHANGED", "공개 안전정보가 변경되어 재검토가 필요합니다.",
        violations, java.util.Collections.unmodifiableMap(versions));
  }

  public static ApiException validation(String path, String message) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", message,
        List.of(new Violation(path, "INVALID_VALUE", message)));
  }

  // 안전정보를 포함하는 요청의 중첩 위치를 보존함. 원본 예외는 변경하지 않음.
  public ApiException withPathPrefix(String prefix) {
    return new ApiException(status, code, getMessage(), violations.stream()
        .map(v -> new Violation(prefix + v.path(), v.code(), v.message())).toList(), context);
  }
}
