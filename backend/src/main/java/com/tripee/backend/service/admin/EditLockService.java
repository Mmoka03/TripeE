package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.EditLeasePolicy;
import com.tripee.backend.repository.admin.EditLockRepository;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 도시별 편집권을 로그인 세션과 편집 창에 연결하고 같은 도시에 대한 변경을 직렬화함. */
@Service
@Profile("postgres")
public class EditLockService {
  /** 도시별 편집 창 ID와 토큰 해시를 보관하는 HTTP 세션 속성 키임. */
  private static final String BINDINGS = EditLockService.class.getName() + ".bindings";
  private final EditLockRepository locks;
  private final TransactionTemplate transactions;
  private final Clock clock;
  private final SecureRandom random = new SecureRandom();

  /**
   * 도시별 편집권을 관리할 저장소와 시각 기준을 구성함.
   *
   * @param locks 도시 행 잠금과 편집권 조회·갱신을 담당할 저장소
   * @param transactions 잠금 획득부터 작업 완료까지의 트랜잭션 경계를 관리하는 템플릿
   * @param clock 세션 및 요청 시각을 판정할 서버 시계
   */
  public EditLockService(EditLockRepository locks, TransactionTemplate transactions, Clock clock) {
    this.locks = locks;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * 도시 행을 잠근 뒤 만료되지 않은 편집권만 소유자와 만료 시각을 포함해 반환함.
   *
   * @param cityId 처리 대상 도시 ID
   * @return 유효한 잠금의 소유자와 만료 정보 또는 잠금이 없는 상태
   */
  public View view(long cityId) {
    return transactions.execute(status -> {
      locks.lockCity(cityId);
      Instant now = clock.instant();
      Optional<EditLockRepository.Lock> lock = locks.find(cityId).filter(item -> now.isBefore(item.expiresAt()));
      return lock.map(item -> new View(true, actor(item), item.editorId(), item.expiresAt(), now))
          .orElseGet(() -> new View(false, null, null, null, now));
    });
  }

  /**
   * 유효한 편집권이 없는 도시에 새 토큰을 발급하고 토큰 해시를 세션 및 저장소와 연결함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param editorId 편집권을 새로 요청하는 창의 UUID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 이후 편집 요청에 사용할 토큰과 갱신 기준
   * @throws ApiException 로그인 세션이 만료됐거나 해당 도시에 이미 유효한 편집권이 있는 경우
   */
  public Lease acquire(long cityId, long actorId, UUID editorId, HttpSession session) {
    synchronized (session) {
      byte[] bytes = new byte[32];
      random.nextBytes(bytes);
      String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
      String hash = hash(token);
      Lease lease = transactions.execute(status -> {
        locks.lockCity(cityId);
        Instant now = clock.instant();
        AdminSession.requireActive(session, now);
        if (locks.find(cityId).filter(item -> now.isBefore(item.expiresAt())).isPresent()) {
          throw conflict("EDIT_LOCK_HELD", "다른 편집 창이 이 도시를 편집 중입니다.");
        }
        locks.save(cityId, actorId, editorId, hash, now);
        EditLockRepository.Lock current = locks.find(cityId).orElseThrow();
        return new Lease(Long.toString(cityId), actor(current), editorId, token, current.expiresAt(), now,
            EditLeasePolicy.HEARTBEAT_INTERVAL_SECONDS, EditLeasePolicy.DURATION_SECONDS);
      });
      // DB에 잠금을 저장한 뒤에만 세션에 연결하여 획득 실패 시 남는 토큰을 방지함.
      bindings(session).put(cityId, new Binding(hash, editorId));
      return lease;
    }
  }

  /**
   * 도시 잠금을 기다리는 동안 세션이나 편집권이 만료될 수 있으므로 잠금을 얻은 시점에 둘 다 다시 확인함.
   * 편집권만 갱신해 자리를 비운 관리자의 로그인 세션이 연결 확인만으로 연장되지 않게 함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 갱신된 편집권 만료 시각과 계산 기준 서버 시각
   * @throws ApiException 편집권이 만료됐거나 요청자가 현재 소유자가 아닌 경우
   * @see "docs/backend/api-v1.md §3 인증·CSRF·활동 시각"
   */
  public Heartbeat heartbeat(long cityId, long actorId, String token, HttpSession session) {
    synchronized (session) {
      return transactions.execute(status -> {
        locks.lockCity(cityId);
        Instant now = clock.instant();
        AdminSession.requireActive(session, now);
        EditLockRepository.Lock current = requireOwner(cityId, actorId, token, session, now);
        Instant renewed = EditLeasePolicy.nextHeartbeat(current.expiresAt(), now);
        locks.renew(cityId, renewed);
        return new Heartbeat(EditLeasePolicy.expiresAt(renewed), now);
      });
    }
  }

  /**
   * 같은 세션에서 본인이 확인한 편집 창이 여전히 소유자일 때만 새 창의 토큰으로 교체함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param expectedEditorId 상태 조회에서 확인한 기존 창 UUID
   * @param editorId 편집을 이어받을 새 창의 UUID
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 기존 토큰을 대체하는 새 편집 토큰과 만료 정보
   * @throws ApiException 세션과 소유자가 다르거나 확인한 창이 변경 또는 만료된 경우
   */
  public Lease resume(long cityId, long actorId, UUID expectedEditorId, UUID editorId, HttpSession session) {
    synchronized (session) {
      byte[] bytes = new byte[32];
      random.nextBytes(bytes);
      String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
      String hash = hash(token);
      Lease lease = transactions.execute(status -> {
        locks.lockCity(cityId);
        Instant now = clock.instant();
        AdminSession.requireActive(session, now);
        EditLockRepository.Lock current = locks.find(cityId).filter(item -> now.isBefore(item.expiresAt()))
            .orElseThrow(() -> conflict("EDIT_LOCK_EXPIRED", "편집권이 만료되었습니다."));
        Binding bound = bindings(session).get(cityId);
        if (current.actorId() != actorId || bound == null || !current.tokenHash().equals(bound.hash())) {
          throw conflict("EDIT_LOCK_NOT_OWNED", "현재 로그인 세션의 편집권이 아닙니다.");
        }
        // 확인과 재개 사이 다른 창에서 토큰이 교체됐으면 그 편집권을 다시 가져오지 않음.
        if (!current.editorId().equals(expectedEditorId) || current.editorId().equals(editorId)) {
          throw conflict("EDIT_LOCK_CHANGED", "편집 창이 변경되었습니다. 다시 확인해 주세요.");
        }
        locks.save(cityId, actorId, editorId, hash, now);
        return new Lease(Long.toString(cityId), actor(current), editorId, token, now.plusSeconds(300), now, 60, 300);
      });
      bindings(session).put(cityId, new Binding(hash, editorId));
      return lease;
    }
  }

  /**
   * 유효한 편집권은 소유자를 검증해 반납하고 이미 만료됐다면 세션 기록만 정리함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @throws ApiException 현재 활성 편집권의 소유자가 다르거나 로그인 세션이 만료된 경우
   */
  public void release(long cityId, long actorId, String token, HttpSession session) {
    synchronized (session) {
      transactions.executeWithoutResult(status -> {
        locks.lockCity(cityId);
        Instant now = clock.instant();
        AdminSession.requireActive(session, now);
        Optional<EditLockRepository.Lock> lock = locks.find(cityId);
        if (lock.isEmpty() || !now.isBefore(lock.get().expiresAt())) return;
        requireOwner(cityId, actorId, token, session, now);
        locks.delete(cityId);
      });
      bindings(session).remove(cityId);
    }
  }

  /**
   * 게시·삭제로 DB 잠금이 사라질 때 {@code withLease} 안에서 호출함. 롤백 시 편집권을 보존하도록 커밋 후에만 기존 세션 연결을 제거함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param session 커밋 후 기존 편집권 연결만 정리할 세션
   */
  void forgetAfterCommit(long cityId, HttpSession session) {
    Map<Long, Binding> active = bindings(session);
    Binding original = active.get(cityId);
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
      /** 커밋에 성공한 작업의 원래 편집권만 세션에서 제거함. */
      @Override
      public void afterCommit() {
        synchronized (session) {
          // 외부 트랜잭션이 끝나기 전에 다시 획득한 편집권은 유지한다.
          active.remove(cityId, original);
        }
      }
    });
  }

  /**
   * 도시 ID 순으로 잠금을 얻고 로그아웃하는 세션에 저장된 토큰과 일치하는 편집권만 해제함.
   *
   * @param session 로그아웃으로 편집권을 일괄 반납할 로그인 세션
   */
  public void releaseSession(HttpSession session) {
    synchronized (session) {
      HashMap<Long, Binding> snapshot = new HashMap<>(bindings(session));
      // 여러 도시를 동시에 반납해도 잠금 획득 순서가 뒤집히지 않도록 도시 ID순으로 처리함.
      transactions.executeWithoutResult(status -> snapshot.entrySet().stream()
          .sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            locks.lockCityIfPresent(entry.getKey());
            locks.deleteIfTokenMatches(entry.getKey(), entry.getValue().hash());
          }));
      bindings(session).clear();
    }
  }

  /**
   * 도시 행 잠금과 세션 모니터를 유지한 채 세션과 편집권을 재확인하고 같은 트랜잭션에서 작업을 실행함.
   *
   * @param <T> 편집권으로 보호되는 작업이 반환하는 타입
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param operation 소유권이 확인된 뒤 잠금을 보유한 채 실행할 작업
   * @return 작업의 실행 결과, 반환값 없는 작업에서는 {@code null}일 수 있음
   * @throws ApiException 세션이나 편집권을 확인할 수 없거나 작업이 거부된 경우
   */
  public <T> T withLease(long cityId, long actorId, String token, HttpSession session,
                         Supplier<T> operation) {
    synchronized (session) {
      return transactions.execute(status -> {
        locks.lockCity(cityId);
        Instant now = clock.instant();
        AdminSession.requireActive(session, now);
        requireOwner(cityId, actorId, token, session, now);
        return operation.get();
      });
    }
  }

  /**
   * 편집권이 만료되지 않았고 관리자, 세션의 창 ID와 요청 토큰이 모두 일치하는지 확인함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param actorId 로그인한 관리자 ID
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @param now 서버에서 확인한 현재 시각
   * @return 요청자와 토큰이 일치하는 현재 잠금 행
   * @throws ApiException 유효한 잠금이 없거나 관리자·세션·편집 창·토큰이 일치하지 않는 경우
   */
  private EditLockRepository.Lock requireOwner(long cityId, long actorId, String token, HttpSession session, Instant now) {
    EditLockRepository.Lock current = locks.find(cityId)
        .orElseThrow(() -> conflict("EDIT_LOCK_EXPIRED", "편집권이 만료되었습니다."));
    if (!now.isBefore(current.expiresAt())) throw conflict("EDIT_LOCK_EXPIRED", "편집권이 만료되었습니다.");
    Binding bound = bindings(session).get(cityId);
    if (token == null || token.isBlank() || bound == null || current.actorId() != actorId
        || !current.editorId().equals(bound.editorId()) || !current.tokenHash().equals(bound.hash())
        || !MessageDigest.isEqual(current.tokenHash().getBytes(StandardCharsets.US_ASCII),
            hash(token).getBytes(StandardCharsets.US_ASCII))) {
      throw conflict("EDIT_LOCK_NOT_OWNED", "이 세션의 편집권이 아닙니다.");
    }
    return current;
  }

  /**
   * 로그인 세션별로 편집 중인 도시와 해당 창의 토큰 해시를 보관함.
   *
   * @param session 요청한 관리자의 로그인 상태를 확인할 HTTP 세션
   * @return 도시 ID로 편집권 연결을 찾는 세션 내 가변 맵, 최초 접근 시 빈 맵
   */
  @SuppressWarnings("unchecked")
  private static Map<Long, Binding> bindings(HttpSession session) {
    Map<Long, Binding> bindings = (Map<Long, Binding>) session.getAttribute(BINDINGS);
    if (bindings == null) {
      bindings = new HashMap<>();
      session.setAttribute(BINDINGS, bindings);
    }
    return bindings;
  }

  /**
   * 토큰 원문을 보관하지 않고 소유권을 대조할 수 있도록 해시를 계산함.
   *
   * @param token 현재 편집 창이 받은 {@code X-Edit-Lock-Token} 원문
   * @return SHA-256 해시의 16진수 문자열
   */
  private static String hash(String token) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  /**
   * 편집권 소유자를 나타낼 때 토큰을 제외하고 필요한 정보만 전달함.
   *
   * @param lock 현재 도시의 편집권 행
   * @return 소유자 ID와 표시명
   */
  private static Actor actor(EditLockRepository.Lock lock) {
    return new Actor(Long.toString(lock.actorId()), lock.displayName());
  }

  /**
   * 요청한 편집권과 현재 상태가 일치하지 않는 이유를 알림.
   *
   * @param code 호출자가 오류 원인을 구분하는 서비스 코드
   * @param message 관리자에게 제공할 오류 설명
   * @return 편집권 관련 409 예외
   */
  private static ApiException conflict(String code, String message) {
    return new ApiException(HttpStatus.CONFLICT, code, message);
  }

  /**
   * 같은 로그인에서도 창마다 다른 토큰을 사용하도록 세션 연결을 식별함.
   *
   * @param hash 해당 편집권 토큰의 해시
   * @param editorId 편집권을 획득한 창 UUID
   */
  private record Binding(String hash, UUID editorId) implements Serializable {}
  /**
   * 잠금 상태에 노출할 관리자 정보를 나타냄.
   *
   * @param id 편집권을 소유한 관리자 ID
   * @param displayName 화면에 표시할 관리자 이름
   */
  public record Actor(String id, String displayName) {}
  /**
   * 편집 진입 전에 보여 줄 잠금 상태를 토큰 없이 제공함.
   *
   * @param isLocked 조회 시각에 유효한 편집권 존재 여부
   * @param owner 잠금 소유자, 잠금이 없으면 {@code null}
   * @param editorInstanceId 현재 편집 창 UUID, 잠금이 없으면 {@code null}
   * @param expiresAt 만료 시각, 잠금이 없으면 {@code null}
   * @param serverTime 응답의 기준이 된 서버 시각
   */
  public record View(boolean isLocked, Actor owner, UUID editorInstanceId, Instant expiresAt, Instant serverTime) {}
  /**
   * 편집 창이 이후 요청에 사용할 토큰, 갱신 주기 및 서버 기준 만료 시각을 전달함.
   *
   * @param cityId 처리 대상 도시 ID
   * @param owner 편집권을 소유한 관리자
   * @param editorInstanceId 편집권이 발급된 창 UUID
   * @param leaseToken 이후 요청 헤더로 보낼 편집 토큰 원문
   * @param expiresAt 서버가 계산한 편집권 만료 시각
   * @param serverTime 응답의 기준이 된 서버 시각
   * @param heartbeatIntervalSeconds 연결을 갱신할 권장 주기(초)
   * @param leaseDurationSeconds 마지막 갱신 이후의 유효 기간(초)
   */
  public record Lease(String cityId, Actor owner, UUID editorInstanceId, String leaseToken,
                      Instant expiresAt, Instant serverTime, int heartbeatIntervalSeconds, int leaseDurationSeconds) {}
  /**
   * 연결 확인 후 클라이언트가 만료까지 남은 시간을 계산할 기준을 제공함.
   *
   * @param expiresAt 서버가 계산한 편집권 만료 시각
   * @param serverTime 응답의 기준이 된 서버 시각
   */
  public record Heartbeat(Instant expiresAt, Instant serverTime) {}
}
