package com.tripee.backend.common.exception;

/**
 * path는 요청 본문 기준 JSON Pointer이며 입력값·내부 오류 원문을 포함하지 않음.
 *
 * @param path 문제가 발생한 필드의 JSON Pointer. 본문 전체를 가리키면 빈 문자열
 * @param code 항목별로 구분되는 검증 실패 코드
 * @param message 관리자가 해당 값을 수정할 수 있도록 안내하는 문구
 */
public record Violation(String path, String code, String message) {}
