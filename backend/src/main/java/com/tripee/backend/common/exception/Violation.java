package com.tripee.backend.common.exception;

/** path는 요청 본문 기준 JSON Pointer이며 입력값·내부 오류 원문을 포함하지 않음. */
public record Violation(String path, String code, String message) {}
