package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.SourceRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** JPA와 JDBC를 함께 사용하는 관리자 작업에서 한 트랜잭션의 조회와 롤백 결과가 일치하는지 검증함. */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
class JpaJdbcTransactionPostgresTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired SourceRepository sources;
  @Autowired com.tripee.backend.repository.admin.AdminCityRepository cities;
  @Autowired com.tripee.backend.repository.admin.PhotoRepository photos;
  @Autowired com.tripee.backend.repository.admin.AuditRepository audit;
  @Autowired com.tripee.backend.repository.admin.PhotoCleanupRepository cleanup;
  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate transactions;

  /** JPA로 등록한 출처를 커밋 전에 JDBC로 읽을 수 있고 롤백 후에는 조회되지 않는지 확인함. */
  @Test
  void jpaInsertAndJdbcReadShareTransactionAndRollbackTogether() {
    String id = transactions.execute(status -> {
      SourceRepository.Source created = sources.create("https://example.org/transaction-test", "트랜잭션 검증", null);
      assertThat(created.createdAt()).isNotNull();
      assertThat(jdbc.sql("select count(*) from source_document where id = :id")
          .param("id", Long.parseLong(created.id())).query(Integer.class).single()).isEqualTo(1);
      status.setRollbackOnly();
      return created.id();
    });
    assertThat(sources.find(Long.parseLong(id))).isEmpty();
  }

  /** 같은 트랜잭션에서 생성한 도시와 사진을 즉시 조회할 수 있고 롤백하면 감사 이력까지 사라지는지 확인함. */
  @Test
  void jdbcCityQuerydslReadsJpaPhotoAndAuditRollbackTogether() {
    long[] ids = transactions.execute(status -> {
      long city = cities.create(1, 1, null, null, null, null, null).cityId();
      assertThat(cities.find(city).id()).isEqualTo(Long.toString(city));
      long photo = Long.parseLong(photos.insert(city, "rollback.png", "https://example.org/photo",
          null, null, null, null, false).id());
      assertThat(jdbc.sql("select count(*) from photo_asset where id=:id")
          .param("id", photo).query(Integer.class).single()).isEqualTo(1);
      // 롤백 전에 감사 이력이 실제로 생성됐는지 확인하고 같은 ID로 롤백 결과를 조회함.
      long event = Long.parseLong(audit.list(city, null, 1).getFirst().get("id").asString());
      status.setRollbackOnly();
      return new long[]{city, photo, event};
    });
    assertThat(jdbc.sql("select count(*) from city where id=:id").param("id", ids[0])
        .query(Integer.class).single()).isZero();
    assertThat(photos.storageKey(ids[1], true)).isEmpty();
    assertThat(audit.find(ids[2])).isEmpty();
  }

  /** 사진 등록 후 같은 트랜잭션에서 도시를 삭제하면 정리 대상에 추가되고 롤백 후 정리 요청과 감사 이력이 남지 않는지 확인함. */
  @Test
  void mixedJpaPhotoInsertJdbcCityDeleteAndCleanupAreAtomic() {
    long[] ids = transactions.execute(status -> {
      long city = cities.create(1, 1, null, null, null, null, null).cityId();
      long photo = Long.parseLong(photos.insert(city, "delete-in-transaction.png", "https://example.org/photo",
          null, null, null, null, false).id());
      cities.delete(city, 1);
      assertThat(photos.storageKey(photo, true)).isEmpty();
      assertThat(cleanup.pending()).contains("delete-in-transaction.png");
      status.setRollbackOnly();
      return new long[]{city, photo};
    });
    assertThat(photos.storageKey(ids[1], true)).isEmpty();
    assertThat(cleanup.pending()).doesNotContain("delete-in-transaction.png");
    assertThat(audit.list(ids[0], null, 10)).isEmpty();
  }
}
