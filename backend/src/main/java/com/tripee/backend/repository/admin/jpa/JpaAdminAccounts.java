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
  public JpaAdminAccounts(EntityManager entities) { this.entities = entities; }

  /** 로그인 ID가 일치하면 비활성 계정도 활성 상태를 포함해 반환함. */
  @Override @Transactional(readOnly = true)
  public Optional<Account> find(String loginId) {
    return entities.createQuery("select a from AdminAccountEntity a where a.loginId = :login", AdminAccountEntity.class)
        .setParameter("login", loginId).getResultStream()
        .map(a -> new Account(a.id().toString(), a.displayName(), a.passwordHash(), a.active())).findFirst();
  }
}
