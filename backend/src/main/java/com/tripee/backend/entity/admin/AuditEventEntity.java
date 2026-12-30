package com.tripee.backend.entity.admin;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

/** 도시가 삭제된 뒤에도 당시 작업자와 전후 상태를 조회하기 위한 읽기 전용 감사 기록임. 쓰기는 JDBC에서 처리함. */
@Entity
@Table(name = "audit_event")
@Immutable
public class AuditEventEntity {
  /** 개별 작업의 상세 조회와 다음 페이지 경계에 사용하는 이벤트 ID. */
  @Id
  @Column(name = "id") private Long id;
  /** 변경 당시 작업한 관리자 계정 ID. */
  @Column(name = "actor_id") private Long actorId;
  /** 도시 삭제 후에도 이력을 조회할 수 있도록 유지하는 원래 도시 ID. */
  @Column(name = "city_ref_id") private Long cityRefId;
  /** 작업과 관련된 일반 버전 ID로 연결된 버전이 없으면 {@code null}. */
  @Column(name = "revision_ref_id") private Long revisionRefId;
  /** 안전정보 변경 또는 게시 시점에 연결된 안전 버전 ID. */
  @Column(name = "safety_revision_ref_id") private Long safetyRevisionRefId;
  /** 게시·폐기·공개 상태 변경 등 작업 종류를 구분하는 코드. */
  @Column(name = "action") private String action;
  /** 같은 종류의 과거 기록도 저장 당시의 JSON 형식으로 해석하기 위한 버전. */
  @Column(name = "snapshot_schema_version") private Integer snapshotSchemaVersion;
  /** 변경 직전의 JSON 스냅샷으로 생성처럼 이전 상태가 없으면 비어 있을 수 있음. */
  @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
  @Column(name = "before_data") private String beforeData;
  /** 변경 결과의 JSON 스냅샷으로 게시 당시 내용을 조회하는 데 사용함. */
  @org.hibernate.annotations.JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
  @Column(name = "after_data") private String afterData;
  /** 요청 수신 시각과 구분되는 DB의 감사 기록 시각. */
  @Column(name = "occurred_at") private java.time.Instant occurredAt;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected AuditEventEntity() {}
}
