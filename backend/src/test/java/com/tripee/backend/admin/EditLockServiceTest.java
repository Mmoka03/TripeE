package com.tripee.backend.admin;

import com.tripee.backend.repository.admin.EditLockRepository;
import com.tripee.backend.service.admin.EditLockService;
import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.common.exception.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 세션 유효 기간과 편집 잠금 소유권에 따라 획득, 재개, 갱신과 쓰기를 허용하는 조건을 검증함. */
@Tag("service")
class EditLockServiceTest {
  private final EditLockRepository repository = mock(EditLockRepository.class);
  private final TransactionTemplate transactions = mock(TransactionTemplate.class);
  private final Instant now = Instant.parse("2026-11-19T00:00:00Z");
  private final EditLockService service = new EditLockService(repository, transactions, Clock.fixed(now, ZoneOffset.UTC));

  /** 모의 트랜잭션에서 서비스의 콜백을 직접 실행해 잠금 검사와 저장소 호출을 검증할 수 있도록 설정함. */
  @SuppressWarnings("unchecked")
  private void executeCallbacks() {
    when(transactions.execute(any())).thenAnswer(call ->
        ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(null));
  }

  /** 도시 잠금을 기다리는 동안 세션이 만료되면 편집 권한을 새로 저장하지 않는지 확인함. */
  @Test
  void sessionExpiringWhileWaitingForCityLockCannotAcquireLease() {
    executeCallbacks();
    Clock clock = mock(Clock.class);
    when(clock.instant()).thenReturn(now);
    var guarded = new EditLockService(repository, transactions, clock);
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    UUID editor = UUID.randomUUID();
    doAnswer(call -> {
      when(clock.instant()).thenReturn(now.plusSeconds(3600));
      return null;
    }).when(repository).lockCity(1);
    when(repository.find(1)).thenReturn(Optional.empty(), Optional.of(new EditLockRepository.Lock(
        7, "A", editor, "hash", now.plusSeconds(3900))));
    assertThatThrownBy(() -> guarded.acquire(1, 7, editor, session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("SESSION_EXPIRED"));
    verify(repository, never()).save(anyLong(), anyLong(), any(), anyString(), any());
  }

  /** 편집 잠금이 유효하더라도 유휴 시간이 지난 세션은 갱신할 수 없는지 확인함. */
  @Test
  void idleSessionCannotRenewAnOtherwiseValidLease() {
    executeCallbacks();
    Clock clock = mock(Clock.class);
    when(clock.instant()).thenReturn(now);
    EditLockService guarded = new EditLockService(repository, transactions, clock);
    MockHttpSession session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now.minusSeconds(3599)));
    UUID editor = UUID.randomUUID();
    String[] savedHash = new String[1];
    doAnswer(call -> { savedHash[0] = call.getArgument(3); return null; })
        .when(repository).save(eq(1L), eq(7L), eq(editor), anyString(), eq(now));
    when(repository.find(1)).thenAnswer(call -> savedHash[0] == null ? Optional.empty()
        : Optional.of(new EditLockRepository.Lock(7, "A", editor, savedHash[0], now.plusSeconds(300))));
    EditLockService.Lease lease = guarded.acquire(1, 7, editor, session);
    // 잠금 유효 시간은 남았지만 요청이 DB 잠금을 기다리는 사이 비활동 세션이 만료됨.
    doAnswer(call -> { when(clock.instant()).thenReturn(now.plusSeconds(1)); return null; })
        .when(repository).lockCity(1);
    assertThatThrownBy(() -> guarded.heartbeat(1, 7, lease.leaseToken(), session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("SESSION_EXPIRED"));
    verify(repository, never()).renew(anyLong(), any());
  }

  /**
   * 도시 잠금 대기 중 세션이 무효화되면 편집 작업을 401로 거부하고 잠금 행을 변경하지 않는지 확인함.
   *
   * @param operation 도시 잠금을 얻기 전에 세션을 무효화할 편집권 작업의 종류
   */
  @ParameterizedTest
  @ValueSource(strings = {"acquire", "resume", "heartbeat", "release", "write"})
  @SuppressWarnings("unchecked")
  void sessionInvalidatedWhileWaitingForCityLockReturnsUnauthorized(String operation) {
    executeCallbacks();
    doAnswer(call -> {
      ((java.util.function.Consumer<org.springframework.transaction.TransactionStatus>) call.getArgument(0))
          .accept(null);
      return null;
    }).when(transactions).executeWithoutResult(any());
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    doAnswer(call -> { session.invalidate(); return null; }).when(repository).lockCity(1);
    when(repository.find(1)).thenReturn(Optional.empty());
    assertThatThrownBy(() -> {
      switch (operation) {
        case "acquire" -> service.acquire(1, 7, UUID.randomUUID(), session);
        case "resume" -> service.resume(1, 7, UUID.randomUUID(), UUID.randomUUID(), session);
        case "heartbeat" -> service.heartbeat(1, 7, "token", session);
        case "release" -> service.release(1, 7, "token", session);
        default -> service.withLease(1, 7, "token", session, () -> "saved");
      }
    }).isInstanceOfSatisfying(ApiException.class, e -> {
      assertThat(e.status().value()).isEqualTo(401);
      assertThat(e.code()).isEqualTo("SESSION_EXPIRED");
    });
    verify(repository, never()).save(anyLong(), anyLong(), any(), anyString(), any());
    verify(repository, never()).renew(anyLong(), any());
    verify(repository, never()).delete(anyLong());
  }

  /** 같은 관리자라도 유효한 잠금이 남아 있으면 다른 편집기에서 잠금을 중복 획득할 수 없는지 확인함. */
  @Test
  void activeLeaseBlocksEvenSameAdministrator() {
    executeCallbacks();
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    when(repository.find(1)).thenReturn(Optional.of(new EditLockRepository.Lock(
        7, "A", UUID.randomUUID(), "hash", now.plusSeconds(1))));
    assertThatThrownBy(() -> service.acquire(1, 7, UUID.randomUUID(), session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_HELD"));
    verify(repository, never()).save(anyLong(), anyLong(), any(), anyString(), any());
  }

  /** 소유 세션에서 잠금을 재개하면 토큰이 교체되고 이전 토큰이나 이전 편집기 ID를 재사용할 수 없는지 확인함. */
  @Test
  void resumeRotatesTokenAndRejectsOldEditorStaleConfirmationAndOtherSession() {
    executeCallbacks();
    MockHttpSession session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    EditLockRepository.Lock[] stored = new EditLockRepository.Lock[1];
    doAnswer(call -> {
      stored[0] = new EditLockRepository.Lock(call.getArgument(1), "A", call.getArgument(2),
          call.getArgument(3), now.plusSeconds(300));
      return null;
    }).when(repository).save(eq(1L), anyLong(), any(), anyString(), eq(now));
    when(repository.find(1)).thenAnswer(call -> Optional.ofNullable(stored[0]));
    EditLockService.Lease first = service.acquire(1, 7, UUID.randomUUID(), session);
    var otherSession = new MockHttpSession();
    otherSession.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    assertThatThrownBy(() -> service.resume(1, 8, first.editorInstanceId(), UUID.randomUUID(), session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
    assertThatThrownBy(() -> service.resume(1, 7, first.editorInstanceId(), UUID.randomUUID(), otherSession))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
    EditLockService.Lease resumed = service.resume(1, 7, first.editorInstanceId(), UUID.randomUUID(), session);
    assertThat(resumed.leaseToken()).isNotEqualTo(first.leaseToken());
    assertThat(service.withLease(1, 7, resumed.leaseToken(), session, () -> "saved")).isEqualTo("saved");
    assertThatThrownBy(() -> service.withLease(1, 7, first.leaseToken(), session, () -> "bad"))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
    assertThatThrownBy(() -> service.heartbeat(1, 7, first.leaseToken(), session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
    assertThatThrownBy(() -> service.resume(1, 7, first.editorInstanceId(), UUID.randomUUID(), session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_CHANGED"));
    stored[0] = new EditLockRepository.Lock(7, "A", resumed.editorInstanceId(), stored[0].tokenHash(), now);
    assertThatThrownBy(() -> service.resume(1, 7, resumed.editorInstanceId(), UUID.randomUUID(), session))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_EXPIRED"));
  }

  /** 만료된 잠금 조회 시 저장된 행을 삭제하지 않고 소유자가 없는 잠금 해제 상태를 반환하는지 확인함. */
  @Test
  void expiredLeaseAppearsUnlockedWithoutWriting() {
    executeCallbacks();
    when(repository.find(1)).thenReturn(Optional.of(new EditLockRepository.Lock(
        7, "A", UUID.randomUUID(), "hash", now)));
    EditLockService.View view = service.view(1);
    assertThat(view.isLocked()).isFalse();
    assertThat(view.owner()).isNull();
    verify(repository, never()).delete(anyLong());
  }

  /** 토큰의 해시만 저장하고 다른 세션에서의 토큰 사용과 만료 후 갱신을 차단하는지 확인함. */
  @Test
  void tokenCannotBeUsedFromAnotherSessionAndExpiredTokenCannotBeRenewed() throws Exception {
    executeCallbacks();
    MockHttpSession originalSession = new MockHttpSession();
    MockHttpSession otherSession = new MockHttpSession();
    originalSession.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    otherSession.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    UUID editor = UUID.randomUUID();
    String[] savedHash = new String[1];
    doAnswer(call -> {
      savedHash[0] = call.getArgument(3);
      return null;
    }).when(repository).save(eq(1L), eq(7L), eq(editor), anyString(), eq(now));
    when(repository.find(1)).thenAnswer(call -> savedHash[0] == null ? Optional.empty()
        : Optional.of(new EditLockRepository.Lock(7, "A", editor, savedHash[0], now.plusSeconds(300))));

    EditLockService.Lease lease = service.acquire(1, 7, editor, originalSession);
    String expectedHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
        .digest(lease.leaseToken().getBytes(StandardCharsets.UTF_8)));
    assertThat(savedHash[0]).isEqualTo(expectedHash).isNotEqualTo(lease.leaseToken());
    assertThatThrownBy(() -> service.heartbeat(1, 7, lease.leaseToken(), otherSession))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
    when(repository.find(1)).thenReturn(Optional.of(new EditLockRepository.Lock(
        7, "A", editor, savedHash[0], now)));
    assertThatThrownBy(() -> service.heartbeat(1, 7, lease.leaseToken(), originalSession))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_EXPIRED"));
    verify(repository, never()).renew(anyLong(), any());
  }

  /** 유효한 세션에서 소유자와 토큰이 일치할 때만 잠금을 갱신하거나 편집 작업을 실행하는지 확인함. */
  @Test
  void validOwnerCanRenewAndUseLeaseWhileOtherActorsAndTokensCannot() {
    executeCallbacks();
    MockHttpSession session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    UUID editor = UUID.randomUUID();
    String[] savedHash = new String[1];
    doAnswer(call -> { savedHash[0] = call.getArgument(3); return null; })
        .when(repository).save(eq(1L), eq(7L), eq(editor), anyString(), eq(now));
    when(repository.find(1)).thenAnswer(call -> savedHash[0] == null ? Optional.empty()
        : Optional.of(new EditLockRepository.Lock(7, "A", editor, savedHash[0], now.plusSeconds(300))));
    EditLockService.Lease lease = service.acquire(1, 7, editor, session);
    assertThat(service.withLease(1, 7, lease.leaseToken(), session, () -> "saved")).isEqualTo("saved");
    assertThat(service.heartbeat(1, 7, lease.leaseToken(), session).expiresAt()).isEqualTo(now.plusSeconds(300));
    verify(repository).renew(1, now);
    assertThatThrownBy(() -> service.withLease(1, 8, lease.leaseToken(), session, () -> "bad"))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
    assertThatThrownBy(() -> service.withLease(1, 7, "wrong", session, () -> "bad"))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("EDIT_LOCK_NOT_OWNED"));
    session.removeAttribute(AdminSession.ATTRIBUTE);
    assertThatThrownBy(() -> service.withLease(1, 7, lease.leaseToken(), session, () -> "bad"))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("SESSION_EXPIRED"));
  }
}
