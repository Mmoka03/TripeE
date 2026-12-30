package com.tripee.backend.entity.city;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

/** 도시의 공개 상태와 일반 게시본·초안·안전 게시본의 참조를 읽는 전용 모델임. 버전 전환은 JDBC에서 처리함. */
@Entity
@Table(name = "city")
@Immutable
public class CityEntity {
  /** 여러 게시 버전과 초안이 공유하는 도시 ID. */
  @Id
  @Column(name = "id") private Long id;
  /** 국가명과 공통 안전 공지를 연결할 소속 국가 ID. */
  @Column(name = "country_id") private Long countryId;
  /** 지도 노출 범위를 정하는 {@code HIDDEN}, {@code PREPARING}, {@code PUBLIC} 중 하나. */
  @Column(name = "visibility") private String visibility;
  /** 현재 일반 게시본 ID로 비공개 전환 후에도 게시본이 남아 있을 수 있음. */
  @Column(name = "published_revision_id") private Long publishedRevisionId;
  /** 현재 편집 중인 일반 초안 ID로 초안이 없으면 {@code null}. */
  @Column(name = "draft_revision_id") private Long draftRevisionId;
  /** 일반 콘텐츠 게시와 별개로 갱신할 수 있는 현재 안전 게시본 ID. */
  @Column(name = "published_safety_revision_id") private Long publishedSafetyRevisionId;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected CityEntity() {}
}
