package com.tripee.backend;

import java.nio.file.Path;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Shared isolated DB for the postgresContainerTest task; external postgresTest remains opt-in. */
public abstract class PostgresIntegrationTestBase {
  private static final String APP_PASSWORD = UUID.randomUUID().toString();
  private static PostgreSQLContainer database;

  /**
   * 격리 테스트를 선택한 경우에만 Spring의 접속 정보를 컨테이너의 앱 계정으로 교체함.
   *
   * @param properties 격리 DB의 JDBC 주소와 앱 계정 접속 정보를 등록할 Spring 테스트 환경
   */
  @DynamicPropertySource
  static void isolatedDatabase(DynamicPropertyRegistry properties) {
    if (!Boolean.getBoolean("tripee.testcontainers")) return;
    PostgreSQLContainer container = database();
    properties.add("spring.datasource.url", container::getJdbcUrl);
    properties.add("spring.datasource.username", () -> "tripee_backend");
    properties.add("spring.datasource.password", () -> APP_PASSWORD);
  }

  /**
   * Flyway 재실행 시 추가 적용이 없는지 확인하고 앱 권한과 기준 데이터를 설정한 컨테이너를 공유함.
   *
   * @return 마이그레이션과 기준 데이터 구성을 마친 공유 PostgreSQL 컨테이너
   */
  static synchronized PostgreSQLContainer database() {
    if (database != null) return database;
    // 초안 저장 테스트에서 SQL 실행 횟수를 집계할 수 있도록 PostgreSQL 시작 시 통계 모듈을 로드함.
    PostgreSQLContainer container = new PostgreSQLContainer("postgres:18.6-trixie")
        .withCommand("postgres", "-c", "shared_preload_libraries=pg_stat_statements")
        .withDatabaseName("tripee").withUsername("postgres").withPassword(UUID.randomUUID().toString());
    try {
      container.start();
      Flyway flyway = Flyway.configure()
          .dataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword())
          .schemas("tripee")
          .locations("filesystem:" + Path.of("db/migrations").toAbsolutePath())
          .validateMigrationNaming(true)
          .placeholderReplacement(false)
          .cleanDisabled(true)
          .load();
      flyway.migrate();
      flyway.validate();
      if (flyway.migrate().migrationsExecuted != 0) {
        throw new IllegalStateException("Unexpected migrations on second run");
      }
      container.copyFileToContainer(MountableFile.forHostPath(Path.of("../infra/provision-backend.sql").toAbsolutePath()), "/tmp/provision.sql");
      // 관리자 계정으로 권한을 부여한 다음 애플리케이션에는 실제 백엔드 역할로 접속하도록 설정함.
      run(container, "env", "TRIPEE_DB_PASSWORD=" + APP_PASSWORD, "psql", "-X", "-U", "postgres", "-d", "tripee",
          "-v", "ON_ERROR_STOP=1", "--single-transaction", "-f", "/tmp/provision.sql");
      run(container, "psql", "-X", "-U", "postgres", "-d", "tripee", "-v", "ON_ERROR_STOP=1", "-c", """
          CREATE EXTENSION pg_stat_statements;
          INSERT INTO tripee.admin_account(id,login_id,password_hash,display_name) OVERRIDING SYSTEM VALUE
            VALUES (1,'test-a','test-placeholder','A'),(2,'test-b','test-placeholder','B');
          INSERT INTO tripee.country(id,code,name_ko,name_en) OVERRIDING SYSTEM VALUE VALUES (1,'JP','일본','Japan');
          INSERT INTO tripee.tag(code,label_ko,label_en) VALUES ('HISTORY','역사','History');
          INSERT INTO tripee.city(id,country_id) OVERRIDING SYSTEM VALUE VALUES (1,1);
          SELECT setval(pg_get_serial_sequence('tripee.city','id'), 1, true);
          """);
      database = container;
      return container;
    } catch (Exception failure) {
      container.stop();
      if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new IllegalStateException("Isolated PostgreSQL setup failed", failure);
    }
  }

  /**
   * 컨테이너 초기화 중 권한 설정이나 데이터 준비 명령이 실패하면 테스트 시작을 중단함.
   *
   * @param container 명령을 실행할 격리 PostgreSQL 컨테이너
   * @param command 컨테이너 내부에서 실행할 프로그램과 인자
   */
  private static void run(PostgreSQLContainer container, String... command) throws Exception {
    Container.ExecResult result = container.execInContainer(command);
    if (result.getExitCode() != 0) throw new IllegalStateException("PostgreSQL initialization failed: " + result.getStderr());
  }
}
