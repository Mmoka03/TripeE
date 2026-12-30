package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.repository.admin.AdminCityRepository;
import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 경합 재현에 실패한 테스트가 다음 테스트의 DB 상태를 변경하지 않는지 검증함. */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
class PostgresContentionTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired TransactionTemplate transactions;
  @Autowired JdbcClient jdbc;

  /** 첫 요청의 커밋 직전 실패로 잠금이 풀려도 대기하던 연결이 수행한 UPDATE는 롤백되어야 함. */
  @Test
  void failedFirstCommitRollsBackTheWaitingWrite() {
    long city = cities.create(1, 1, "교토", "Kyoto", "소개", BigDecimal.ONE, BigDecimal.ONE).cityId();
    PostgresContention contention = new PostgresContention(transactions, jdbc);
    IllegalStateException failure = new IllegalStateException("첫 요청 커밋 실패");
    CompletableFuture<Integer> waiterStatus = new CompletableFuture<>();

    assertThatThrownBy(() -> contention.run(() -> {
      jdbc.sql("select id from city where id=? for update").param(city).query(Long.class).single();
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        /**
         * 선행 작업이 모두 끝난 뒤 커밋 직전에 예외를 발생시켜 잠금 해제와 커밋 성공을 구분함.
         *
         * @param readOnly 트랜잭션의 읽기 전용 여부로, 이 테스트에서는 값과 무관하게 실패를 주입함
         */
        @Override
        public void beforeCommit(boolean readOnly) {
          throw failure;
        }

        /**
         * 후속 작업이 끝나기 전에 스레드가 취소되어 롤백 결함이 가려지는 상황을 막음.
         *
         * @param status 선행 트랜잭션의 완료 상태로, 상태와 관계없이 후속 작업 종료를 기다림
         */
        @Override
        public void afterCompletion(int status) {
          // 스레드 취소가 먼저 실행돼 잘못된 커밋을 가리지 않도록 두 번째 트랜잭션의 종료까지 기다림.
          waiterStatus.completeOnTimeout(STATUS_UNKNOWN, 5, TimeUnit.SECONDS).join();
        }
      });
    }, () -> {
      int updated = jdbc.sql("update city set visibility='PREPARING' where id=?").param(city).update();
      assertThat(updated).isOne();
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        /**
         * 두 번째 연결이 변경을 확정했는지 롤백했는지 검사할 수 있도록 결과를 기록함.
         *
         * @param status 후속 트랜잭션 종료 시 전달된 완료 상태
         */
        @Override
        public void afterCompletion(int status) {
          waiterStatus.complete(status);
        }
      });
      return updated;
    })).isSameAs(failure);

    assertThat(waiterStatus.getNow(TransactionSynchronization.STATUS_UNKNOWN))
        .isEqualTo(TransactionSynchronization.STATUS_ROLLED_BACK);
    assertThat(cities.find(city).visibility()).isEqualTo("HIDDEN");
  }
}
