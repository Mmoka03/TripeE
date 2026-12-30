package com.tripee.backend.repository.admin;

import java.util.Optional;

/** 관리자 인증에 필요한 계정 정보를 조회함. */
public interface AdminAccounts {
  /** 로그인 ID와 일치하는 계정의 활성 여부와 인증 정보를 반환함. */
  Optional<Account> find(String loginId);
  /** 비밀번호 대조에 사용할 해시와 로그인 후 사용할 관리자 ID 및 표시 이름을 묶어 전달함. */
  record Account(String id, String displayName, String passwordHash, boolean active) {}
}
