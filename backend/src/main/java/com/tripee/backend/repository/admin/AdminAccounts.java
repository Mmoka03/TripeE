package com.tripee.backend.repository.admin;

import java.util.Optional;

/** 관리자 인증에 필요한 계정 정보를 조회함. */
public interface AdminAccounts {
  /**
   * 로그인 ID와 일치하는 계정의 활성 여부와 인증 정보를 반환함.
   *
   * @param loginId 관리자가 입력한 로그인 ID
   * @return 활성 여부를 포함한 인증용 계정. 일치하는 계정이 없으면 빈 결과
   */
  Optional<Account> find(String loginId);
  /**
   * 비밀번호 대조에 사용할 해시와 로그인 후 사용할 관리자 ID 및 표시 이름을 묶어 전달함.
   *
   * @param id 인증 후 세션과 작업 이력에 사용할 관리자 ID
   * @param displayName 편집권 소유자와 작업자 표시에 쓸 이름
   * @param passwordHash 비밀번호 대조에만 사용하는 비공개 해시
   * @param active 로그인이 허용된 계정인지 여부
   */
  record Account(String id, String displayName, String passwordHash, boolean active) {}
}
