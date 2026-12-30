package com.tripee.backend.admin;

import com.tripee.backend.controller.admin.*;
import com.tripee.backend.service.admin.*;
import com.tripee.backend.repository.admin.*;
import com.tripee.backend.repository.admin.AdminAccounts;
import com.tripee.backend.config.admin.*;


import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** 임시 계정과 태그를 사용해 PostgreSQL에서 로그인 정보와 편집용 사전을 조회하는 동작을 검증함. */
@Tag("postgres")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
@Sql(statements = {
    "CREATE TEMP TABLE admin_account AS SELECT id, login_id, display_name, password_hash, is_active FROM tripee.admin_account WITH NO DATA",
    "INSERT INTO pg_temp.admin_account VALUES (9007199254740993, 'admin', 'A', 'test-hash', true)",
    "CREATE TEMP TABLE tag AS SELECT id, code, label_ko, label_en, is_active FROM tripee.tag WITH NO DATA",
    "INSERT INTO pg_temp.tag VALUES (1, 'OLD', '이전', 'Old', false)"
})
@Tag("repository")
class AdminAccountsPostgresTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired AdminAccounts accounts;
  @Autowired AdminDictionaryController dictionaries;

  /** 큰 계정 ID와 활성 상태를 정확히 읽고, SQL 구문이 섞인 ID는 일치하지 않으며 비활성 태그도 조회되는지 확인함. */
  @Test
  void readsLoginFieldsAndRetainsInactiveTagsForEditing() {
    AdminAccounts.Account account = accounts.find("admin").orElseThrow();
    assertThat(account.id()).isEqualTo("9007199254740993");
    assertThat(account.displayName()).isEqualTo("A");
    assertThat(account.active()).isTrue();
    assertThat(accounts.find("' OR true --")).isEmpty();
    assertThat(dictionaries.tags().items()).hasSize(1);
    assertThat(dictionaries.tags().items().getFirst().isActive()).isFalse();
    assertThat(dictionaries.countries()).isNotNull();
  }
}
