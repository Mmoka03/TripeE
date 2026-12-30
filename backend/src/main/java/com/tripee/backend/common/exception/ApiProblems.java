package com.tripee.backend.common.exception;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** 컨트롤러와 요청 바인딩 과정의 예외를 공통 {@code ProblemDetail} 응답으로 변환함. */
@RestControllerAdvice
@Order(-1)
public class ApiProblems {
  private static final Logger log = LoggerFactory.getLogger(ApiProblems.class);

  /**
   * 요청 경로, 서비스 오류 코드와 요청별 추적 ID를 포함한 오류 응답을 만듦.
   *
   * @param status 클라이언트에 보낼 HTTP 응답 상태
   * @param code 클라이언트가 오류 원인에 따라 처리 방식을 선택할 서비스 코드
   * @param detail 입력 원문이나 내부 예외를 노출하지 않는 오류 안내 문구
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return 요청 경로와 추적 ID가 포함된 공통 오류 본문
   */
  public static ProblemDetail problem(HttpStatus status, String code, String detail, HttpServletRequest request) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setType(URI.create("about:blank"));
    problem.setInstance(URI.create(request.getRequestURI()));
    problem.setProperty("code", code);
    problem.setProperty("traceId", UUID.randomUUID().toString());
    return problem;
  }

  /**
   * 서비스가 제공한 충돌 정보와 필드별 위반 사유가 있을 때만 응답에 추가함.
   *
   * @param ex 서비스가 결정한 상태와 원인 및 선택적인 검증 결과
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return 오류에 따라 검증 항목과 충돌 정보를 포함한 응답 본문
   */
  @ExceptionHandler(ApiException.class)
  ProblemDetail applicationError(ApiException ex, HttpServletRequest request) {
    ProblemDetail response = problem(ex.status(), ex.code(), ex.getMessage(), request);
    if (!ex.context().isEmpty()) response.setProperty("context", ex.context());
    if (!ex.violations().isEmpty()) response.setProperty("violations", ex.violations());
    return response;
  }

  /**
   * 본문 해석에 실패하면 원문을 노출하지 않고 요청 형식 오류를 알림.
   *
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return 400 오류. JSON 문법 또는 본문 타입을 확인하라는 안내
   */
  @ExceptionHandler(HttpMessageNotReadableException.class)
  ProblemDetail malformedBody(HttpServletRequest request) {
    return problem(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "요청 본문을 확인해 주세요.", request);
  }

  /**
   * 필수 헤더 누락을 400 요청 오류로 처리함.
   *
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return 필수 헤더 누락을 나타내는 400 오류 본문
   */
  @ExceptionHandler(MissingRequestHeaderException.class)
  ProblemDetail missingHeader(HttpServletRequest request) {
    return problem(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "필수 요청 헤더를 확인해 주세요.", request);
  }

  /**
   * 멀티파트 요청에서 필수 항목이 빠진 경우를 처리함.
   *
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return 필수 멀티파트 항목 누락을 나타내는 400 오류 본문
   */
  @ExceptionHandler(MissingServletRequestPartException.class)
  ProblemDetail missingPart(HttpServletRequest request) {
    return problem(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "필수 요청 항목을 확인해 주세요.", request);
  }

  /**
   * 요청의 미디어 형식을 지원하지 않으면 415를 반환함.
   *
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return 지원하지 않는 요청 형식을 나타내는 415 오류 본문
   */
  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ProblemDetail unsupportedMedia(HttpServletRequest request) {
    return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 요청 형식입니다.", request);
  }

  /**
   * 업로드 크기 제한을 넘은 요청을 413으로 처리함.
   *
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return 업로드 크기 초과를 나타내는 413 오류 본문
   */
  @ExceptionHandler(MaxUploadSizeExceededException.class)
  ProblemDetail tooLarge(HttpServletRequest request) {
    return problem(HttpStatus.PAYLOAD_TOO_LARGE, "PAYLOAD_TOO_LARGE", "요청 크기를 확인해 주세요.", request);
  }

  /**
   * 조회 조건의 누락, 타입 변환 실패와 검증 오류를 {@code INVALID_QUERY}로 통일함.
   *
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return 잘못된 조회 조건을 나타내는 400 오류 본문
   */
  @ExceptionHandler({HandlerMethodValidationException.class, MissingServletRequestParameterException.class,
      MethodArgumentTypeMismatchException.class})
  ProblemDetail invalidParameter(HttpServletRequest request) {
    return problem(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "조회 조건을 확인해 주세요.", request);
  }

  /**
   * 데이터 접근 실패 시 내부 오류를 숨기고 응답과 로그에 같은 추적 ID를 남김.
   *
   * @param request 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @return SQL과 연결 정보를 제외한 500 오류 본문
   */
  @ExceptionHandler(DataAccessException.class)
  ProblemDetail databaseError(HttpServletRequest request) {
    ProblemDetail response = problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "데이터를 조회할 수 없습니다.", request);
    log.error("Database query failed at {} (traceId={})", request.getRequestURI(),
        response.getProperties().get("traceId"));
    return response;
  }
}
