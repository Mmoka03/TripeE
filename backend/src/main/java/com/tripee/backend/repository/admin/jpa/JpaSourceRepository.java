package com.tripee.backend.repository.admin.jpa;

import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.entity.admin.SourceDocumentEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 출처 문서의 발행 정보를 저장하고 검색 조건에 맞는 문서를 조회함. */
@Repository
@Profile("postgres")
public class JpaSourceRepository implements SourceRepository {
  private final EntityManager entities;
  /**
   * 출처 등록 후 DB가 부여한 값까지 다시 읽을 수 있도록 구성함.
   *
   * @param entities 출처 문서를 저장하고 검색할 영속성 관리자
   */
  public JpaSourceRepository(EntityManager entities) { this.entities = entities; }

  /**
   * 발행처 유형과 채널이 생략되면 두 값 모두 UNKNOWN으로 저장함.
   *
   * @param url 출처 문서의 원문 주소
   * @param title 등록한 문서 제목
   * @param publisher 발행처 이름. 알려지지 않았으면 {@code null}
   * @return 새 문서 ID와 DB 등록 시각을 포함한 출처 정보
   */
  @Override @Transactional
  public Source create(String url, String title, String publisher) {
    return create(url, title, publisher, "UNKNOWN", "UNKNOWN", null);
  }

  /**
   * 출처 저장 후 엔티티를 다시 읽어 DB가 부여한 등록 시각까지 반환함.
   *
   * @param url 출처 문서의 원문 주소
   * @param title 등록한 문서 제목
   * @param publisher 발행처 이름. 알려지지 않았으면 {@code null}
   * @param publisherType 발행처 분류. 미분류는 {@code UNKNOWN}
   * @param channel 원문 게시 채널. 미분류는 {@code UNKNOWN}
   * @param sourcePublishedAt 원문의 발행 시각. 확인되지 않았으면 {@code null}
   * @return 새 문서 ID와 DB 등록 시각을 포함한 출처 정보
   */
  @Override @Transactional
  public Source create(String url, String title, String publisher, String publisherType,
                       String channel, Instant sourcePublishedAt) {
    var source = new SourceDocumentEntity(url, title, publisher, publisherType, channel, sourcePublishedAt);
    entities.persist(source);
    // 등록 시각은 DB가 부여하므로 INSERT를 먼저 실행하고 저장된 행에서 값을 읽음.
    entities.flush();
    entities.refresh(source);
    return map(source);
  }

  /**
   * 문서 ID로 출처를 조회하고 해당 문서가 없으면 빈 결과를 반환함.
   *
   * @param id 등록된 출처 문서 ID
   * @return 등록된 출처 정보. ID가 일치하는 문서가 없으면 빈 결과
   */
  @Override @Transactional(readOnly = true)
  public Optional<Source> find(long id) {
    return Optional.ofNullable(entities.find(SourceDocumentEntity.class, id)).map(JpaSourceRepository::map);
  }

  /**
   * 제목, URL, 발행처에서 대소문자 구분 없이 검색한 결과를 ID 내림차순으로 제한해 반환함.
   *
   * @param before 이 ID보다 작은 문서만 조회하며 첫 페이지는 {@code null}
   * @param query 제목·주소·발행처 검색어. 빈 문자열이면 검색어 제한을 생략함
   * @param fetchLimit 다음 페이지 확인용 여분을 포함한 최대 조회 건수
   * @return 문서 ID 내림차순 검색 결과. 일치하는 문서가 없으면 빈 목록
   */
  @Override @Transactional(readOnly = true)
  public List<Source> list(Long before, String query, int fetchLimit) {
    // 첫 페이지에는 상한 조건과 파라미터를 모두 생략해 가장 큰 ID부터 조회함.
    String condition = before == null ? "" : " and s.id < :before";
    TypedQuery<SourceDocumentEntity> q = entities.createQuery("""
        select s from SourceDocumentEntity s
        where (:query = '' or locate(lower(:query), lower(s.title)) > 0
          or locate(lower(:query), lower(s.url)) > 0
          or locate(lower(:query), lower(coalesce(s.publisher, ''))) > 0)
        """ + condition + " order by s.id desc", SourceDocumentEntity.class)
        .setParameter("query", query).setMaxResults(fetchLimit);
    if (before != null) q.setParameter("before", before);
    return q.getResultStream().map(JpaSourceRepository::map).toList();
  }

  /**
   * 출처 엔티티를 조회와 등록에 공통으로 사용하는 응답으로 변환함.
   *
   * @param e DB에서 읽은 출처 문서
   * @return 문자열 ID와 원문 및 등록 정보를 담은 출처
   */
  private static Source map(SourceDocumentEntity e) {
    return new Source(e.id().toString(), e.url(), e.title(), e.publisher(), e.createdAt(),
        e.publisherType(), e.channel(), e.sourcePublishedAt());
  }
}
