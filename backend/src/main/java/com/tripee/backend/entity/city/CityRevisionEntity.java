package com.tripee.backend.entity.city;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

/** 관리자 목록과 지도 조회에서 도시별 초안과 게시본의 기본 정보를 구분해 읽는 불변 매핑임. */
@Entity
@Table(name = "city_revision")
@Immutable
public class CityRevisionEntity {
  /** 도시의 특정 초안이나 과거 게시본을 가리키는 전역 ID. */
  @Id
  @Column(name = "id") private Long id;
  /** 버전 소속 확인과 다른 도시의 버전 참조 방지에 사용하는 도시 ID. */
  @Column(name = "city_id") private Long cityId;
  /** 같은 도시 내에서 버전을 구분하는 번호로 개별 저장 횟수와 구분함. */
  @Column(name = "revision_no") private Integer revisionNo;
  /** 이 버전에서 사용할 한국어 도시명으로 작성 중에는 생략할 수 있음. */
  @Column(name = "name_ko") private String nameKo;
  /** 이 버전에서 사용할 영어 도시명으로 작성 중에는 생략할 수 있음. */
  @Column(name = "name_en") private String nameEn;
  /** 지도 핀의 위도(도 단위). 표시하려면 경도와 함께 필요함. */
  @Column(name = "latitude") private java.math.BigDecimal latitude;
  /** 지도 핀의 경도(도 단위). 작성 전에는 위도와 함께 비어 있을 수 있음. */
  @Column(name = "longitude") private java.math.BigDecimal longitude;
  /** 같은 초안 안에서 변경을 감지하도록 저장할 때 갱신하는 버전 값. */
  @Column(name = "edit_version") private Long editVersion;
  /** 게시를 확정한 시각. 아직 초안이면 {@code null}. */
  @Column(name = "published_at") private java.time.Instant publishedAt;
  /** 게시한 관리자 ID. 게시 시각과 함께 설정됨. */
  @Column(name = "published_by") private Long publishedBy;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected CityRevisionEntity() {}
}
