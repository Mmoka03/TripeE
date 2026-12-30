package com.tripee.backend.repository.admin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 일반 콘텐츠와 안전정보가 참조할 출처 문서를 등록하고 조회함. */
public interface SourceRepository {
  /** 발행처 유형과 채널을 알 수 없는 출처를 발행 시각 없이 등록함. */
  default Source create(String url, String title, String publisher) {
    return create(url, title, publisher, "UNKNOWN", "UNKNOWN", null);
  }
  /** 발행처의 유형, 전달 채널, 원문 발행 시각을 포함해 출처를 등록함. */
  Source create(String url, String title, String publisher, String publisherType, String channel, Instant sourcePublishedAt);
  /** 출처 ID로 문서의 발행 정보와 등록 정보를 조회함. */
  Optional<Source> find(long id);
  /** 제목, URL, 발행처를 검색해 기준 ID보다 앞선 문서를 지정한 수만큼 조회함. */
  List<Source> list(Long before, String query, int fetchLimit);
  /** 원문의 발행 시각과 시스템 등록 시각을 구분해 출처 정보를 전달함. */
  record Source(String id, String url, String title, String publisher, Instant createdAt,
                String publisherType, String channel, Instant sourcePublishedAt) {
    public Source(String id, String url, String title, String publisher, Instant createdAt) {
      this(id, url, title, publisher, createdAt, "UNKNOWN", "UNKNOWN", null);
    }
  }
}
