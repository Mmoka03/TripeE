package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.AuditRepository;
import com.tripee.backend.repository.admin.EditLockRepository;
import com.tripee.backend.service.admin.AdminCityService;
import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.DraftService;
import com.tripee.backend.service.admin.EditLockService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** PostgreSQL에서 여러 편집자가 같은 도시의 잠금을 획득하거나 재개할 때 소유권과 만료 시각을 검증함. */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
class EditLockConcurrencyPostgresTest extends com.tripee.backend.PostgresIntegrationTestBase {
  @Autowired EditLockService locks;
  @Autowired JdbcClient jdbc;
  @Autowired AdminCityService admin;
  @Autowired AdminCityRepository cities;
  @Autowired TransactionTemplate transactions;

  @Autowired EditLockRepository rows;
  @Autowired DraftService drafts;
  @Autowired AuditRepository audit;
  @Autowired ObjectMapper json;

  /**
   * 서버 시각이 달라져도 편집권의 만료 및 갱신 기준이 일관적인지 검사할 서비스를 구성함.
   *
   * @param time 테스트에서 현재 시각으로 사용할 기준값
   * @return 실제 잠금 저장소와 고정된 UTC 시계를 사용하는 편집권 서비스
   */
  private EditLockService at(Instant time) {
    return new EditLockService(rows, transactions, Clock.fixed(time, ZoneOffset.UTC));
  }

  /** 갱신 요청의 시각이 이전보다 이르더라도 만료 시각이 앞당겨지지 않고 응답과 DB 값이 일치하는지 확인함. */
  @Test
  void heartbeatKeepsResponseAndStoredExpiryAlignedEvenWhenClockMovesBack() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    Instant start = Instant.parse("2026-12-17T00:00:00Z");
    MockHttpSession session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", start));
    EditLockService.Lease lease = at(start).acquire(city, 1, UUID.randomUUID(), session);
    assertThat(lease.heartbeatIntervalSeconds()).isEqualTo(60);
    assertThat(lease.leaseDurationSeconds()).isEqualTo(300);
    assertThat(lease.expiresAt()).isEqualTo(start.plusSeconds(300));
    assertThat(rows.find(city).orElseThrow().expiresAt()).isEqualTo(lease.expiresAt());

    EditLockService.Heartbeat renewed = at(start.plusSeconds(60)).heartbeat(city, 1, lease.leaseToken(), session);
    assertThat(renewed.expiresAt()).isEqualTo(start.plusSeconds(360));
    assertThat(rows.find(city).orElseThrow().expiresAt()).isEqualTo(renewed.expiresAt());

    EditLockService.Heartbeat delayed = at(start.plusSeconds(59)).heartbeat(city, 1, lease.leaseToken(), session);
    assertThat(delayed.expiresAt()).isEqualTo(renewed.expiresAt());
    assertThat(rows.find(city).orElseThrow().expiresAt()).isEqualTo(delayed.expiresAt());
  }

  /** 만료 직후 다음 편집자가 잠금을 획득하면 이전 편집자의 지연 요청과 로그아웃이 잠금과 초안, 이력에 영향을 주지 않는지 확인함. */
  @Test
  void lateRequestsAndLogoutCannotDisplaceNextEditorAtExpiry() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    MockHttpSession sessionA = new MockHttpSession();
    MockHttpSession sessionB = new MockHttpSession();
    Instant boundary = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    sessionA.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", boundary.minusSeconds(300)));
    sessionB.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("2", "B", boundary));
    String old = at(boundary.minusSeconds(300)).acquire(city, 1, UUID.randomUUID(), sessionA).leaseToken();
    assertThat(at(boundary.minusMillis(1)).view(city).isLocked()).isTrue();
    assertThat(at(boundary).view(city).isLocked()).isFalse();
    String token = at(boundary).acquire(city, 2, UUID.randomUUID(), sessionB).leaseToken();
    Versioned<JsonNode> draftBefore = drafts.find(city, 2, token, sessionB);
    List<JsonNode> events = audit.list(city, null, 10);
    JsonNode input = json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":null,"tagline":null,
         "tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
    for (Runnable delayed : java.util.List.<Runnable>of(
        () -> locks.heartbeat(city, 1, old, sessionA),
        () -> drafts.replace(city, 1, old, draftBefore.version(), input, sessionA),
        () -> locks.release(city, 1, old, sessionA))) {
      org.assertj.core.api.Assertions.assertThatThrownBy(delayed::run)
          .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
    }
    locks.releaseSession(sessionA);
    assertThat(locks.heartbeat(city, 2, token, sessionB)).isNotNull();
    assertThat(drafts.find(city, 2, token, sessionB)).isEqualTo(draftBefore);
    assertThat(audit.list(city, null, 10)).isEqualTo(events);
    assertThat(drafts.replace(city, 2, token, draftBefore.version(), input, sessionB).version())
        .isNotEqualTo(draftBefore.version());
    locks.releaseSession(sessionB);
  }

  /** 도시 삭제를 롤백하면 잠금을 유지하고 커밋하면 삭제한 도시의 세션 연결만 해제하는지 확인함. */
  @Test
  void committedDeletionForgetsOnlyThatCityAndRollbackKeepsOwnership() {
    MockHttpSession session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", Instant.now()));
    long first = cities.create(1, 1, null, null, null, null, null).cityId();
    long second = cities.create(1, 1, null, null, null, null, null).cityId();
    EditLockService.Lease firstLease = locks.acquire(first, 1, UUID.randomUUID(), session);
    EditLockService.Lease secondLease = locks.acquire(second, 1, UUID.randomUUID(), session);
    String id = Long.toString(first);
    String version = admin.find(id).version();
    transactions.executeWithoutResult(status -> {
      admin.delete(id, firstLease.leaseToken(), version, 1, session);
      assertThat(RepositoryFixtures.hasBinding(session, first)).isTrue();
      status.setRollbackOnly();
    });
    assertThat(locks.heartbeat(first, 1, firstLease.leaseToken(), session)).isNotNull();
    admin.delete(id, firstLease.leaseToken(), version, 1, session);
    assertThat(RepositoryFixtures.hasBinding(session, first)).isFalse();
    assertThat(locks.heartbeat(second, 1, secondLease.leaseToken(), session)).isNotNull();
    locks.releaseSession(session);
    assertThat(locks.view(second).isLocked()).isFalse();
  }

  /** 같은 잠금을 동시에 재개하면 한 요청만 성공하고 이전 토큰으로 편집하거나 잠금을 해제할 수 없는지 확인함. */
  @Test
  void competingResumptionsHaveOneWinnerAndInvalidateOriginalToken() throws Exception {
    long city = jdbc.sql("insert into city(country_id) values (1) returning id").query(Long.class).single();
    MockHttpSession session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", Instant.now()));
    EditLockService.Lease original = locks.acquire(city, 1, UUID.randomUUID(), session);
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Callable<Boolean> resume = () -> {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("concurrent start timed out");
        try { locks.resume(city, 1, original.editorInstanceId(), UUID.randomUUID(), session); return true; }
        catch (ApiException changed) { assertThat(changed.code()).isEqualTo("EDIT_LOCK_CHANGED"); return false; }
      };
      Future<Boolean> firstResume = pool.submit(resume);
      Future<Boolean> secondResume = pool.submit(resume);
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      assertThat(List.of(firstResume.get(10, TimeUnit.SECONDS), secondResume.get(10, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> locks.withLease(city, 1, original.leaseToken(), session, () -> "bad"))
          .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> locks.release(city, 1, original.leaseToken(), session))
          .isInstanceOf(ApiException.class);
      assertThat(locks.view(city).isLocked()).isTrue();
    } finally { pool.shutdownNow(); locks.releaseSession(session); }
  }

  /** 한 세션을 정리해도 다른 세션의 도시 잠금은 유지되고 갱신할 수 있는지 확인함. */
  @Test
  void releasingASessionDoesNotReleaseAnotherSessionsLock() {
    long cityA = jdbc.sql("insert into city(country_id) values (1) returning id").query(Long.class).single();
    long cityB = jdbc.sql("insert into city(country_id) values (1) returning id").query(Long.class).single();
    MockHttpSession sessionA = new MockHttpSession();
    MockHttpSession sessionB = new MockHttpSession();
    sessionA.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", Instant.now()));
    sessionB.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("2", "B", Instant.now()));
    EditLockService.Lease leaseA = locks.acquire(cityA, 1, UUID.randomUUID(), sessionA);
    EditLockService.Lease leaseB = locks.acquire(cityB, 2, UUID.randomUUID(), sessionB);
    assertThat(locks.view(cityA).isLocked()).isTrue();
    locks.releaseSession(sessionA);
    assertThat(locks.view(cityA).isLocked()).isFalse();
    assertThat(locks.view(cityB).isLocked()).isTrue();
    assertThat(locks.heartbeat(cityB, 2, leaseB.leaseToken(), sessionB)).isNotNull();
    assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> locks.heartbeat(cityA, 1, leaseA.leaseToken(), sessionA)))
        .isInstanceOf(ApiException.class);
    locks.release(cityB, 2, leaseB.leaseToken(), sessionB);
    assertThat(locks.view(cityB).isLocked()).isFalse();
  }

  /** 두 관리자가 같은 도시에서 동시에 편집을 시작하면 한 명만 잠금을 획득하는지 확인함. */
  @Test
  void twoAdministratorsCompetingForTheSameCityHaveExactlyOneWinner() throws Exception {
    long cityId = Long.parseLong(System.getenv("TRIPEE_TEST_CITY_ID"));
    var ready = new CountDownLatch(2);
    var start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Callable<Boolean> editorA = attempt(cityId, 1, ready, start);
      Callable<Boolean> editorB = attempt(cityId, 2, ready, start);
      Future<Boolean> resultA = pool.submit(editorA);
      Future<Boolean> resultB = pool.submit(editorB);
      assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      assertThat(List.of(resultA.get(10, TimeUnit.SECONDS), resultB.get(10, TimeUnit.SECONDS)))
          .containsExactlyInAnyOrder(true, false);
      assertThat(locks.view(cityId).isLocked()).isTrue();
    } finally {
      pool.shutdownNow();
    }
  }

  /**
   * 별도 세션에서 시작 신호를 기다린 뒤 잠금 획득을 시도하고 다른 사용자가 선점한 경우에만 실패로 집계함.
   *
   * @param cityId 두 관리자가 동시에 편집권을 요청할 도시 ID
   * @param actor 이번 요청의 관리자 ID
   * @param ready 세션 준비 완료를 호출자에게 알리는 래치
   * @param start 두 요청을 동시에 시작시키는 래치
   * @return 편집권을 획득하면 참, 다른 창이 이미 보유 중이면 거짓을 반환하는 작업
   */
  private Callable<Boolean> attempt(long cityId, long actor, CountDownLatch ready, CountDownLatch start) {
    return () -> {
      var session = new MockHttpSession();
      session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession(Long.toString(actor), "test", Instant.now()));
      ready.countDown();
      if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("concurrent start timed out");
      try {
        locks.acquire(cityId, actor, UUID.randomUUID(), session);
        return true;
      } catch (ApiException conflict) {
        assertThat(conflict.code()).isEqualTo("EDIT_LOCK_HELD");
        return false;
      }
    };
  }
}
