package com.tripee.backend.repository.admin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 일반 콘텐츠와 안전정보가 참조할 출처 문서를 등록하고 조회함. */
public interface SourceRepository {
  /**
   * 발행처 유형과 채널을 알 수 없는 출처를 발행 시각 없이 등록함.
   *
   * @param url 출처 문서의 원문 주소
   * @param title 등록한 문서 제목
   * @param publisher 발행처 이름. 알려지지 않았으면 {@code null}
   * @return 새 문서 ID와 DB 등록 시각을 포함한 출처 정보
   */
  default Source create(String url, String title, String publisher) {
    return create(url, title, publisher, "UNKNOWN", "UNKNOWN", null);
  }
  /**
   * 발행처의 유형, 전달 채널, 원문 발행 시각을 포함해 출처를 등록함.
   *
   * @param url 출처 문서의 원문 주소
   * @param title 등록한 문서 제목
   * @param publisher 발행처 이름. 알려지지 않았으면 {@code null}
   * @param publisherType 발행처 분류. 미분류는 {@code UNKNOWN}
   * @param channel 원문 게시 채널. 미분류는 {@code UNKNOWN}
   * @param sourcePublishedAt 원문의 발행 시각. 확인되지 않았으면 {@code null}
   * @return 새 문서 ID와 DB 등록 시각을 포함한 출처 정보
   */
  Source create(String url, String title, String publisher, String publisherType, String channel, Instant sourcePublishedAt);
  /**
   * 출처 ID로 문서의 발행 정보와 등록 정보를 조회함.
   *
   * @param id 등록된 출처 문서 ID
   * @return 등록된 출처 정보. ID가 일치하는 문서가 없으면 빈 결과
   */
  Optional<Source> find(long id);
  /**
   * 제목, URL, 발행처를 검색해 기준 ID보다 앞선 문서를 지정한 수만큼 조회함.
   *
   * @param before 이 ID보다 작은 문서만 조회하며 첫 페이지는 {@code null}
   * @param query 제목·주소·발행처 검색어. 빈 문자열이면 검색어 제한을 생략함
   * @param fetchLimit 다음 페이지 확인용 여분을 포함한 최대 조회 건수
   * @return 문서 ID 내림차순 검색 결과. 일치하는 문서가 없으면 빈 목록
   */
  List<Source> list(Long before, String query, int fetchLimit);
  /**
   * 원문의 발행 시각과 시스템 등록 시각을 구분해 출처 정보를 전달함.
   *
   * @param id 등록된 출처 문서 ID
   * @param url 출처 문서의 원문 주소
   * @param title 등록한 문서 제목
   * @param publisher 발행처 이름. 알려지지 않았으면 {@code null}
   * @param createdAt 서비스에 출처를 등록한 시각
   * @param publisherType 발행처 분류. 미분류는 {@code UNKNOWN}
   * @param channel 원문 게시 채널. 미분류는 {@code UNKNOWN}
   * @param sourcePublishedAt 원문의 발행 시각. 확인되지 않았으면 {@code null}
   */
  record Source(String id, String url, String title, String publisher, Instant createdAt,
                String publisherType, String channel, Instant sourcePublishedAt) {
    /**
     * 기존 형식으로 생성한 출처는 발행처 유형과 채널을 미분류로 두고 원문 발행 시각을 비움.
     *
     * @param id 등록된 출처 문서 ID
     * @param url 출처 문서의 원문 주소
     * @param title 등록한 문서 제목
     * @param publisher 발행처 이름. 알려지지 않았으면 {@code null}
     * @param createdAt 서비스에 출처를 등록한 시각
     */
    public Source(String id, String url, String title, String publisher, Instant createdAt) {
      this(id, url, title, publisher, createdAt, "UNKNOWN", "UNKNOWN", null);
    }
  }
}
