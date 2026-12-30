package com.tripee.backend.entity.admin;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

/** DB 변경이 확정된 후 파일을 정리하도록 예약 시각과 재시도 상태를 읽는 전용 매핑임. */
@Entity
@Table(name = "photo_cleanup_job")
@Immutable
public class PhotoCleanupJobEntity {
  /** 같은 파일을 중복 예약하지 않도록 작업의 기본 키로 쓰는 저장소 상대 경로. */
  @Id
  @Column(name = "storage_key") private String storageKey;
  /** 최초 정리 요청 시각으로 실행 예정 시각이 같은 작업의 순서를 구분함. */
  @Column(name = "created_at") private java.time.Instant createdAt;
  /** 다음 삭제를 시도할 수 있는 시각. {@code null}은 자동 재시도를 중단한 상태. */
  @Column(name = "next_attempt_at") private java.time.Instant nextAttemptAt;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected PhotoCleanupJobEntity() {}
}
