package com.tripee.backend.repository.admin.jpa;

import com.tripee.backend.repository.admin.AdminAccounts;
import com.tripee.backend.entity.admin.AdminAccountEntity;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 관리자 계정 엔티티에서 인증에 필요한 정보만 추출함. */
@Repository
@Profile("postgres")
public class JpaAdminAccounts implements AdminAccounts {
  private final EntityManager entities;
  /**
   * 로그인 요청에서 사용할 계정 조회를 준비함.
   *
   * @param entities 로그인 ID로 계정 엔티티를 찾을 영속성 관리자
   */
  public JpaAdminAccounts(EntityManager entities) { this.entities = entities; }

  /**
   * 로그인 ID가 일치하면 비활성 계정도 활성 상태를 포함해 반환함.
   *
   * @param loginId 관리자가 입력한 로그인 ID
   * @return 활성 여부를 포함한 인증용 계정. 일치하는 계정이 없으면 빈 결과
   */
  @Override @Transactional(readOnly = true)
  public Optional<Account> find(String loginId) {
    // 로그인 가능 여부는 비밀번호 대조 후 서비스에서 판정하므로 비활성 계정도 여기서는 제외하지 않음.
    return entities.createQuery("select a from AdminAccountEntity a where a.loginId = :login", AdminAccountEntity.class)
        .setParameter("login", loginId).getResultStream()
        .map(a -> new Account(a.id().toString(), a.displayName(), a.passwordHash(), a.active())).findFirst();
  }
}
