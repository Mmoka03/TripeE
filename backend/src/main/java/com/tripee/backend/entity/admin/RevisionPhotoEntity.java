package com.tripee.backend.entity.admin;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

/** 도시 버전과 사진의 연결 여부를 확인하는 읽기 전용 매핑임. 연결 해제와 실제 파일 삭제는 별개임. */
@Entity
@Table(name = "revision_photo")
@Immutable
public class RevisionPhotoEntity {
  /** 특정 도시 버전과 사진 자산 사이의 연결 행 ID. */
  @Id
  @Column(name = "id") private Long id;
  /** 사진의 노출 여부를 판정할 일반 버전 ID. */
  @Column(name = "revision_id") private Long revisionId;
  /** 여러 버전에서 같은 파일을 재사용할 수 있게 하는 사진 자산 ID. */
  @Column(name = "photo_asset_id") private Long photoAssetId;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected RevisionPhotoEntity() {}
}
