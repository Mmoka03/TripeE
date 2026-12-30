package com.tripee.backend.repository.tag.jpa;

import com.tripee.backend.entity.tag.TagEntity;
import com.tripee.backend.repository.tag.TagRepository;
import jakarta.persistence.EntityManager;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 공개 목록에 사용할 태그를 JPA로 조회함. */
@Repository
@Profile("postgres")
public class JpaTagRepository implements TagRepository {
  private final EntityManager entities;
  public JpaTagRepository(EntityManager entities) { this.entities = entities; }
  /** 활성 태그를 ID 오름차순으로 정렬해 공개 응답으로 변환함. */
  @Override @Transactional(readOnly = true)
  public List<PublicTag> listActive() {
    return entities.createQuery("select t from TagEntity t where t.active = true order by t.id", TagEntity.class)
        .getResultStream().map(t -> new PublicTag(t.id().toString(), t.code(), t.labelKo(), t.labelEn(), t.active())).toList();
  }
}
