package com.tripee.backend.entity.admin;

import jakarta.persistence.*;

/** 관리자 로그인 검증에 필요한 비밀번호 해시와 계정 활성 상태를 매핑함. */
@Entity
@Table(name = "admin_account")
public class AdminAccountEntity {
  /** 작업자와 로그인 세션을 연결하는 관리자 계정의 기본 키. */
  @Id private Long id;
  /** 로그인 화면에서 입력하며 계정마다 고유한 문자열. */
  @Column(name = "login_id") private String loginId;
  /** 비밀번호 대조에만 사용하는 해시로 관리자 응답과 감사 이력에서 제외함. */
  @Column(name = "password_hash") private String passwordHash;
  /** 세션과 감사 이력에 표시할 관리자 이름. */
  @Column(name = "display_name") private String displayName;
  /** 비밀번호가 일치하더라도 비활성 계정이면 로그인을 차단함. */
  @Column(name = "is_active") private boolean active;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected AdminAccountEntity() {}

  /**
   * 로그인 ID와 구분되는 계정의 내부 식별자를 제공함.
   *
   * @return 인증 주체로 사용할 관리자 ID
   */
  public Long id() { return id; }

  /**
   * 관리자가 입력한 비밀번호를 검증할 때 사용함.
   *
   * @return 로그인 시 입력한 비밀번호와 대조할 해시
   */
  public String passwordHash() { return passwordHash; }

  /**
   * 로그인 결과에 포함할 관리자 이름을 읽음.
   *
   * @return 로그인한 관리자에게 표시할 이름
   */
  public String displayName() { return displayName; }

  /**
   * 비밀번호가 일치해도 비활성 계정의 로그인을 거부할 수 있도록 함.
   *
   * @return 로그인을 허용할 수 있는 활성 계정이면 참
   */
  public boolean active() { return active; }
}
