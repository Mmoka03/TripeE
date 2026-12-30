package com.tripee.backend.entity.admin;

import jakarta.persistence.*;

/** 관리자 로그인 검증에 필요한 비밀번호 해시와 계정 활성 상태를 매핑함. */
@Entity
@Table(name = "admin_account")
public class AdminAccountEntity {
  @Id private Long id;
  @Column(name = "login_id") private String loginId;
  @Column(name = "password_hash") private String passwordHash;
  @Column(name = "display_name") private String displayName;
  @Column(name = "is_active") private boolean active;
  protected AdminAccountEntity() {}
  public Long id() { return id; }
  public String passwordHash() { return passwordHash; }
  public String displayName() { return displayName; }
  public boolean active() { return active; }
}
