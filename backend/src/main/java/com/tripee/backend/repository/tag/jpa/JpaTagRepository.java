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
  /**
   * 공개 태그 사전의 조회를 구성함.
   *
   * @param entities 활성 태그를 조회할 영속성 관리자
   */
  public JpaTagRepository(EntityManager entities) { this.entities = entities; }
  /**
   * 활성 태그를 ID 오름차순으로 정렬해 공개 응답으로 변환함.
   *
   * @return 태그 ID 오름차순의 활성 태그 목록. 해당 항목이 없으면 빈 목록
   */
  @Override @Transactional(readOnly = true)
  public List<PublicTag> listActive() {
    // 공개 사전에는 새로 사용할 수 있는 태그만 제공해 관리자 사전의 비활성 항목을 노출하지 않음.
    return entities.createQuery("select t from TagEntity t where t.active = true order by t.id", TagEntity.class)
        .getResultStream().map(t -> new PublicTag(t.id().toString(), t.code(), t.labelKo(), t.labelEn(), t.active())).toList();
  }
}
