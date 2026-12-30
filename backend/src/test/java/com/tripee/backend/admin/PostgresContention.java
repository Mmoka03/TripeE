package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * PostgreSQL의 잠금 대기 정보를 이용해 두 요청의 커밋 순서를 제어함.
 *
 * @param transactions 두 요청을 서로 다른 트랜잭션에서 실행할 템플릿
 * @param jdbc 각 연결의 PostgreSQL 프로세스 ID와 잠금 대기 정보를 조회할 클라이언트
 */
record PostgresContention(TransactionTemplate transactions, JdbcClient jdbc) {
  /**
   * 두 번째 요청이 실패한 뒤 호출자가 오류 코드와 충돌 정보를 검증할 수 있도록 API 예외를 반환함.
   *
   * @param first 대상 행을 먼저 잠그고 변경을 확정할 작업
   * @param second 잠금 해제 후 충돌이 발생해야 하는 후속 작업
   * @return 후속 요청의 트랜잭션이 롤백된 뒤 확인한 API 예외
   */
  ApiException conflict(Runnable first, Supplier<?> second) {
    // 트랜잭션 안에서 예외를 잡으면 일부 변경이 커밋될 수 있어 롤백이 끝난 뒤 호출자 스레드에서 검사함.
    ExecutionException failure = assertThrows(ExecutionException.class, () -> run(first, second));
    return assertInstanceOf(ApiException.class, failure.getCause());
  }

  /**
   * 외부 트랜잭션이 없는 테스트에서 호출함. 첫 요청이 잠금을 보유한 동안 별도 연결에서 두 번째 요청을 실행함.
   * 실제 대기가 확인되면 첫 요청을 커밋하고 두 번째 요청의 결과나 예외를 호출자에게 전달함.
   *
   * @param <T> 두 번째 요청이 반환하는 값의 타입
   * @param first 두 번째 요청이 대기하는 동안 잠금을 유지할 선행 작업
   * @param second 별도 연결에서 잠금을 기다린 후 실행할 작업
   * @return 선행 커밋을 확인하고 후속 트랜잭션이 성공한 뒤의 두 번째 작업 결과
   */
  <T> T run(Runnable first, Supplier<T> second) throws Exception {
    AtomicInteger waitingPid = new AtomicInteger();
    AtomicBoolean observed = new AtomicBoolean();
    CompletableFuture<Boolean> firstCommitted = new CompletableFuture<>();
    FutureTask<T> task = new FutureTask<>(() -> transactions.execute(status -> {
      waitingPid.set(prepareConnection());
      T result = second.get();
      // 첫 요청이 롤백돼도 DB 잠금은 풀림. 커밋 확인 전에는 두 번째 요청의 변경을 확정하지 않음.
      if (!observed.get() || !firstCommitted.orTimeout(5, TimeUnit.SECONDS).join()
          || Thread.currentThread().isInterrupted()) {
        throw new AssertionError("첫 요청의 커밋 또는 잠금 대기를 확인하지 못해 두 번째 요청을 롤백합니다.");
      }
      return result;
    }));
    Thread worker = Thread.ofPlatform().daemon().name("postgres-lock-waiter").unstarted(task);
    try {
      transactions.executeWithoutResult(status -> {
        int ownerPid = prepareConnection();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
          /**
           * 잠금이 풀린 원인이 정상 커밋인지 롤백인지 대기 중인 작업에 전달함.
           *
           * @param completionStatus 선행 트랜잭션 종료 시 Spring에서 전달한 완료 상태
           */
          @Override
          public void afterCompletion(int completionStatus) {
            firstCommitted.complete(completionStatus == STATUS_COMMITTED);
          }
        });
        first.run();
        worker.start();
        awaitBlock(ownerPid, waitingPid, task);
        observed.set(true);
      });
      try {
        return task.get(10, TimeUnit.SECONDS);
      } catch (TimeoutException timeout) {
        throw new AssertionError("두 번째 요청의 종료 시간 초과. PID=" + waitingPid.get(), timeout);
      }
    } catch (Exception | Error failure) {
      task.cancel(true);
      try {
        if (worker.isAlive() && !worker.join(Duration.ofSeconds(10))) {
          failure.addSuppressed(new AssertionError("취소한 요청이 종료되지 않았습니다. PID=" + waitingPid.get()));
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        failure.addSuppressed(interrupted);
      }
      throw failure;
    }
  }

  /**
   * 각 트랜잭션에만 잠금 대기와 쿼리 시간 제한을 설정하고 대기 관계 추적에 쓸 PostgreSQL 프로세스 ID를 반환함.
   *
   * @return 잠금 소유자와 대기자를 구분할 현재 DB 연결의 프로세스 ID
   */
  private int prepareConnection() {
    jdbc.sql("set local lock_timeout = '7s'").update();
    jdbc.sql("set local statement_timeout = '9s'").update();
    return jdbc.sql("select pg_backend_pid()").query(Integer.class).single();
  }

  /**
   * 다른 테스트의 잠금 대기를 잘못 감지하지 않도록 첫 연결이 두 번째 연결을 막고 있는지 확인함.
   *
   * @param owner 선행 연결의 PostgreSQL 프로세스 ID
   * @param waiter 두 번째 연결이 준비되면 채워지는 프로세스 ID
   * @param task 실제 잠금 대기 전에 후속 작업이 종료됐는지 확인할 비동기 작업
   */
  private void awaitBlock(int owner, AtomicInteger waiter, FutureTask<?> task) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline && !Thread.currentThread().isInterrupted()) {
      if (task.isDone()) {
        Throwable cause = task.state() == java.util.concurrent.Future.State.FAILED ? task.exceptionNow() : null;
        throw new AssertionError("잠금 대기 전 요청 종료. owner=" + owner + ", waiter=" + waiter.get(), cause);
      }
      if (waiter.get() != 0 && jdbc.sql("select ? = any(pg_blocking_pids(?))")
          .params(owner, waiter.get()).query(Boolean.class).single()) return;
      LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
    }
    throw new AssertionError("지정한 두 연결의 잠금 대기를 확인하지 못했습니다. owner=" + owner
        + ", waiter=" + waiter.get());
  }
}
