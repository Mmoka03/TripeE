package com.tripee.backend;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 실제 앱 계정으로 접속해 기본 스키마와 작업별 PostgreSQL 권한을 검증함. */
@Tag("postgres")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Tag("repository")
class PostgresConnectionTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired
  JdbcClient jdbc;

  /** 기본 스키마가 tripee이고 스키마 이름 없이 도시 테이블을 조회할 수 있는지 확인함. */
  @Test
  void readsTheCityTableInTheApplicationSchema() {
    assertEquals("tripee", jdbc.sql("select current_schema()").query(String.class).single());
    assertTrue(jdbc.sql("select id from city limit 0").query(Long.class).list().isEmpty());
  }

  /** 앱 계정에 도시 등록과 비밀번호 해시 조회를 허용하되 테이블 초기화와 감사 이력 삭제는 제한하는지 확인함. */
  @Test
  void connectsWithLimitedApplicationPrivileges() {
    assertFalse(jdbc.sql("select rolsuper from pg_roles where rolname = current_user")
        .query(Boolean.class).single());
    assertFalse(jdbc.sql("select has_schema_privilege(current_user, 'tripee', 'CREATE')")
        .query(Boolean.class).single());
    assertTrue(jdbc.sql("select has_table_privilege(current_user, 'city', 'INSERT')")
        .query(Boolean.class).single());
    assertFalse(jdbc.sql("select has_table_privilege(current_user, 'city', 'TRUNCATE')")
        .query(Boolean.class).single());
    assertFalse(jdbc.sql("select has_table_privilege(current_user, 'audit_event', 'DELETE')")
        .query(Boolean.class).single());
    assertTrue(jdbc.sql("select has_column_privilege(current_user, 'admin_account', 'password_hash', 'SELECT')")
        .query(Boolean.class).single());
    assertFalse(jdbc.sql("select has_table_privilege(current_user, 'admin_account', 'SELECT')")
        .query(Boolean.class).single());
  }
}
