package com.tripee.backend;

import java.sql.SQLException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 격리 DB의 소유자 계정으로 실패 조건을 설정하고 실제 서비스 요청은 앱 계정으로 실행함. */
public final class PostgresFailureGuard {
  /** 테스트용 제약조건을 설치하는 정적 메서드만 제공함. */
  private PostgresFailureGuard() {}

  /**
   * 지정한 도시와 작업의 감사 기록만 실패시켜 업무 데이터까지 함께 롤백되는지 검사할 수 있도록 함.
   *
   * @param city 감사 이벤트를 차단할 도시 ID
   * @param action 실패시킬 감사 작업 코드
   * @param operation 서비스의 감사 이력 작성을 유발하는 요청
   */
  public static void rejectAudit(long city, String action, Runnable operation) {
    rejectInsert("audit_event", "city_ref_id <> " + city + " or action <> " + literal(action), operation);
  }

  /**
   * 지정한 파일의 정리 요청을 거부해 앞서 저장한 삭제 이력도 롤백되는 상황을 재현함.
   *
   * @param key 정리 요청 테이블에서 거부할 저장 키
   * @param operation 파일 정리 요청을 생성하는 업무 동작
   */
  static void rejectCleanup(String key, Runnable operation) {
    rejectInsert("photo_cleanup_job", "storage_key <> " + literal(key), operation);
  }

  /**
   * 임시 제약조건에 사용할 문자열의 작은따옴표를 이스케이프함.
   *
   * @param value 테스트에서 정한 감사 작업 코드나 파일 키
   * @return 작은따옴표로 감싼 SQL 문자열 리터럴
   */
  private static String literal(String value) {
    return "'" + value.replace("'", "''") + "'";
  }

  /**
   * 기존 행은 검사하지 않고 이후 쓰기에만 적용되는 CHECK 제약조건을 임시로 추가함.
   *
   * @param table 임시 제약조건을 적용할 테스트 대상 테이블
   * @param condition 허용할 행을 정의하는 CHECK 조건식
   * @param operation 조건에 어긋나는 행을 쓰는 서비스 호출
   */
  private static void rejectInsert(String table, String condition, Runnable operation) {
    String name = identifier();
    String alter = "alter table tripee." + table;
    verify(name, "23514", alter + " add constraint " + name + " check (" + condition + ") not valid",
        alter + " drop constraint " + name, operation);
  }

  /**
   * 테스트용 외래 키로 도시 삭제를 막음. {@code deferred} 값에 따라 DELETE 실행 시점과 커밋 시점의 실패를 구분함.
   *
   * @param city 임시 테이블에서 참조해 삭제를 막을 도시 ID
   * @param deferred 참이면 커밋 시점, 거짓이면 삭제문 실행 시점에 제약조건을 검사함
   * @param operation 대상 도시를 삭제하는 서비스 호출
   */
  static void rejectCityDelete(long city, boolean deferred, Runnable operation) {
    String name = identifier();
    String table = "tripee.guard_" + name;
    String timing = deferred ? "deferrable initially deferred" : "not deferrable";
    String setup = "create table " + table + " (city_id bigint constraint " + name
        + " references tripee.city(id) " + timing + "); insert into " + table + " values (" + city + ")";
    verify(name, "23503", setup, "drop table " + table, operation);
  }

  /**
   * 반복 실행 시 임시 제약조건과 테이블 이름이 다른 테스트와 겹치지 않도록 식별자를 생성함.
   *
   * @return 접두어와 하이픈을 제거한 UUID를 조합한 이름
   */
  private static String identifier() {
    return "reject_" + UUID.randomUUID().toString().replace("-", "");
  }

  /**
   * 격리 DB에 제약조건을 설치하고 SQL 상태 코드와 제약조건 이름이 모두 일치하는지 확인함.
   * 검사 중 예외가 발생해도 다음 테스트에 영향을 주지 않도록 설치한 제약조건이나 테이블을 제거함.
   *
   * @param constraint 실패 원인에서 확인할 제약조건 이름
   * @param state 기대하는 PostgreSQL SQLSTATE
   * @param setup 소유자 계정으로 실패 조건을 설치하는 SQL
   * @param teardown 테스트 종료 시 임시 객체를 제거하는 SQL
   * @param operation 앱 계정으로 실행해 실패 원인을 대조할 업무 동작
   */
  private static void verify(String constraint, String state, String setup, String teardown, Runnable operation) {
    if (!Boolean.getBoolean("tripee.testcontainers")) {
      throw new IllegalStateException("실패 재현은 Testcontainers에서만 실행할 수 있습니다.");
    }
    // 테스트 트랜잭션이 서비스의 조기 커밋을 가리지 않도록 검사함.
    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    PostgreSQLContainer db = PostgresIntegrationTestBase.database();
    var owner = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword()));
    owner.setQueryTimeout(10);
    owner.execute(setup);
    try {
      assertThatThrownBy(operation::run).rootCause().isInstanceOfSatisfying(SQLException.class, failure -> {
        assertThat(failure.getSQLState()).isEqualTo(state);
        assertThat(failure.getMessage()).contains(constraint);
      });
    } finally {
      owner.execute(teardown);
    }
  }
}
