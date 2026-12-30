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
  public JpaSourceRepository(EntityManager entities) { this.entities = entities; }

  /** 발행처 유형과 채널이 생략되면 두 값 모두 UNKNOWN으로 저장함. */
  @Override @Transactional
  public Source create(String url, String title, String publisher) {
    return create(url, title, publisher, "UNKNOWN", "UNKNOWN", null);
  }

  /** 출처 저장 후 엔티티를 다시 읽어 DB가 부여한 등록 시각까지 반환함. */
  @Override @Transactional
  public Source create(String url, String title, String publisher, String publisherType,
                       String channel, Instant sourcePublishedAt) {
    var source = new SourceDocumentEntity(url, title, publisher, publisherType, channel, sourcePublishedAt);
    entities.persist(source);
    entities.flush();
    entities.refresh(source);
    return map(source);
  }

  /** 문서 ID로 출처를 조회하고 해당 문서가 없으면 빈 결과를 반환함. */
  @Override @Transactional(readOnly = true)
  public Optional<Source> find(long id) {
    return Optional.ofNullable(entities.find(SourceDocumentEntity.class, id)).map(JpaSourceRepository::map);
  }

  /** 제목, URL, 발행처에서 대소문자 구분 없이 검색한 결과를 ID 내림차순으로 제한해 반환함. */
  @Override @Transactional(readOnly = true)
  public List<Source> list(Long before, String query, int fetchLimit) {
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

  private static Source map(SourceDocumentEntity e) {
    return new Source(e.id().toString(), e.url(), e.title(), e.publisher(), e.createdAt(),
        e.publisherType(), e.channel(), e.sourcePublishedAt());
  }
}
