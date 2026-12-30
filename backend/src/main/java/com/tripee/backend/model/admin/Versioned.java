package com.tripee.backend.model.admin;

/**
 * 현재 데이터와 조건부 변경에 사용하는 불투명 버전 값.
 *
 * @param <T> 관리자 API에서 반환할 데이터 타입
 * @param value 같은 조회 시점의 도시, 초안 또는 안전정보 본문
 * @param version 다음 변경 요청의 {@code If-Match}에 전달할 따옴표 포함 ETag
 */
public record Versioned<T>(T value, String version) {}
