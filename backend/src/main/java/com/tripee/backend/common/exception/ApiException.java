package com.tripee.backend.common.exception;

import java.util.LinkedHashMap;
import org.springframework.http.HttpStatus;
import java.util.List;
import java.util.Map;

/** HTTP 상태와 서비스 오류 코드, 입력 항목별 위반 사유 및 충돌 정보를 전달함. */
public class ApiException extends RuntimeException {
  /** 오류 본문과 HTTP 응답에 공통으로 적용할 상태. */
  private final HttpStatus status;
  /** 상세 문구를 해석하지 않고 원인을 구별할 수 있는 서비스 오류 식별자. */
  private final String code;
  /** 하나의 요청에서 함께 바로잡을 수 있는 필드별 검증 결과. */
  private final List<Violation> violations;
  /** 안전정보 충돌처럼 재시도에 필요한 비교 값을 선택적으로 담는 영역. */
  private final Map<String, String> context;

  /**
   * 항목별 오류나 충돌 정보가 필요 없는 요청 실패를 표현함.
   *
   * @param status 클라이언트에 보낼 HTTP 응답 상태
   * @param code 클라이언트가 오류 원인에 따라 처리 방식을 선택할 서비스 코드
   * @param detail 입력 원문이나 내부 예외를 노출하지 않는 오류 안내 문구
   */
  public ApiException(HttpStatus status, String code, String detail) {
    this(status, code, detail, List.of());
  }

  /**
   * 한 요청에서 확인한 항목별 오류를 원래 순서대로 보존함.
   *
   * @param status 클라이언트에 보낼 HTTP 응답 상태
   * @param code 클라이언트가 오류 원인에 따라 처리 방식을 선택할 서비스 코드
   * @param detail 입력 원문이나 내부 예외를 노출하지 않는 오류 안내 문구
   * @param violations 요청 본문에서 수정할 항목의 경로와 위반 사유. 없으면 빈 목록
   */
  public ApiException(HttpStatus status, String code, String detail, List<Violation> violations) {
    this(status, code, detail, violations, Map.of());
  }

  /**
   * HTTP 응답에 전달할 오류 정보와 위반 목록의 복사본을 보관함.
   *
   * @param status 클라이언트에 보낼 HTTP 응답 상태
   * @param code 클라이언트가 오류 원인에 따라 처리 방식을 선택할 서비스 코드
   * @param detail 입력 원문이나 내부 예외를 노출하지 않는 오류 안내 문구
   * @param violations 요청 본문에서 수정할 항목의 경로와 위반 사유. 없으면 빈 목록
   * @param context 재검토에 사용할 요청 기준과 현재 버전 정보
   */
  private ApiException(HttpStatus status, String code, String detail, List<Violation> violations,
                       Map<String, String> context) {
    super(detail);
    this.context = context;
    this.status = status;
    this.code = code;
    this.violations = List.copyOf(violations);
  }

  /**
   * 오류를 HTTP 응답으로 변환할 때 사용할 상태를 제공함.
   *
   * @return 공통 오류 처리기가 응답에 적용할 HTTP 상태
   */
  public HttpStatus status() {
    return status;
  }

  /**
   * 오류 문구가 바뀌어도 호출자가 같은 실패 원인을 식별하도록 함.
   *
   * @return 화면에서 표시 문구와 독립적으로 비교할 오류 코드
   */
  public String code() {
    return code;
  }

  /**
   * 요청에서 수정할 항목을 한 번에 안내할 수 있도록 검증 결과를 제공함.
   *
   * @return 변경할 수 없는 위반 항목 목록. 항목별 오류가 없으면 빈 목록
   */
  public List<Violation> violations() {
    return violations;
  }

  /**
   * 안전정보 충돌 시 재검토할 두 버전을 오류 응답에 전달함.
   *
   * @return 버전 충돌을 설명하는 부가 정보. 일반 오류에서는 빈 맵
   */
  public Map<String, String> context() {
    return context;
  }

  /**
   * 초안이 참조한 안전정보와 현재 공개본의 ID를 담아 재검토가 필요한 충돌을 알림.
   *
   * @param expectedId 초안의 기준 또는 관리자가 재검토한 안전 버전 ID. 미게시 상태는 {@code null}
   * @param currentId 충돌 판정 시점의 공개 안전 버전 ID. 미게시 상태는 {@code null}
   * @param violations 요청 본문에서 수정할 항목의 경로와 위반 사유. 없으면 빈 목록
   * @return 비교 대상 두 버전을 포함한 409 {@code SAFETY_CHANGED} 예외
   */
  public static ApiException safetyChanged(String expectedId, String currentId, List<Violation> violations) {
    // 최초 게시 전 상태도 비교할 수 있도록 ID 값이 null인 키까지 응답에 남김.
    LinkedHashMap<String, String> versions = new LinkedHashMap<>();
    versions.put("expectedSafetyRevisionId", expectedId);
    versions.put("currentSafetyRevisionId", currentId);
    return new ApiException(HttpStatus.CONFLICT, "SAFETY_CHANGED", "공개 안전정보가 변경되어 재검토가 필요합니다.",
        violations, java.util.Collections.unmodifiableMap(versions));
  }

  /**
   * 잘못된 입력의 JSON 경로와 사유를 422 응답에 포함할 위반 항목으로 만듦.
   *
   * @param path 본문 기준의 JSON Pointer. 루트는 빈 문자열
   * @param message 입력값을 수정하기 위한 사용자 안내
   * @return 한 건의 {@code INVALID_VALUE}를 포함하는 입력 검증 예외
   */
  public static ApiException validation(String path, String message) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", message,
        List.of(new Violation(path, "INVALID_VALUE", message)));
  }

  /**
   * 위반 경로에 상위 경로를 붙인 새 예외를 반환해 중첩된 안전정보의 위치와 원래 오류 정보를 유지함.
   *
   * @param prefix 개별 검증 경로 앞에 붙일 상위 JSON Pointer
   * @return 입력 위치를 조정하고 원본 예외와 같은 HTTP 상태와 부가 정보를 갖는 예외
   */
  public ApiException withPathPrefix(String prefix) {
    return new ApiException(status, code, getMessage(), violations.stream()
        .map(v -> new Violation(prefix + v.path(), v.code(), v.message())).toList(), context);
  }
}
