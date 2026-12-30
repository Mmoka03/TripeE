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
  private static final String BINDINGS = EditLockService.class.getName() + ".bindings";
  private final EditLockRepository locks;
  private final TransactionTemplate transactions;
  private final Clock clock;
  private final SecureRandom random = new SecureRandom();

  public EditLockService(EditLockRepository locks, TransactionTemplate transactions, Clock clock) {
    this.locks = locks;
    this.transactions = transactions;
    this.clock = clock;
  }

  /** 도시 행을 잠근 뒤 만료되지 않은 편집권만 소유자와 만료 시각을 포함해 반환함. */
  public View view(long cityId) {
    return transactions.execute(status -> {
      locks.lockCity(cityId);
      Instant now = clock.instant();
      Optional<EditLockRepository.Lock> lock = locks.find(cityId).filter(item -> now.isBefore(item.expiresAt()));
      return lock.map(item -> new View(true, actor(item), item.editorId(), item.expiresAt(), now))
          .orElseGet(() -> new View(false, null, null, null, now));
    });
  }

  /** 유효한 편집권이 없는 도시에 새 토큰을 발급하고 토큰 해시를 세션 및 저장소와 연결함. */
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
      bindings(session).put(cityId, new Binding(hash, editorId));
      return lease;
    }
  }

  /** 도시 잠금을 얻은 시점을 기준으로 세션과 소유자를 재확인한 뒤 만료 시각을 갱신함. */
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

  /** 같은 세션에서 본인이 확인한 편집 창이 여전히 소유자일 때만 새 창의 토큰으로 교체함. */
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

  /** 유효한 편집권은 소유자를 검증해 반납하고 이미 만료됐다면 세션 기록만 정리함. */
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

  /** 게시·삭제로 DB 잠금이 사라질 때 {@code withLease} 안에서 호출함. 롤백 시 편집권을 보존하도록 커밋 후에만 기존 세션 연결을 제거함. */
  void forgetAfterCommit(long cityId, HttpSession session) {
    Map<Long, Binding> active = bindings(session);
    Binding original = active.get(cityId);
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
      @Override
      public void afterCommit() {
        synchronized (session) {
          // 외부 트랜잭션이 끝나기 전에 다시 획득한 편집권은 유지한다.
          active.remove(cityId, original);
        }
      }
    });
  }

  /** 도시 ID 순으로 잠금을 얻고 로그아웃하는 세션에 저장된 토큰과 일치하는 편집권만 해제함. */
  public void releaseSession(HttpSession session) {
    synchronized (session) {
      HashMap<Long, Binding> snapshot = new HashMap<>(bindings(session));
      transactions.executeWithoutResult(status -> snapshot.entrySet().stream()
          .sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            locks.lockCityIfPresent(entry.getKey());
            locks.deleteIfTokenMatches(entry.getKey(), entry.getValue().hash());
          }));
      bindings(session).clear();
    }
  }

  /** 도시 행 잠금과 세션 모니터를 유지한 채 세션과 편집권을 재확인하고 같은 트랜잭션에서 작업을 실행함. */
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

  /** 편집권이 만료되지 않았고 관리자, 세션의 창 ID와 요청 토큰이 모두 일치하는지 확인함. */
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

  /** 로그인 세션별로 편집 중인 도시와 해당 창의 토큰 해시를 보관함. */
  @SuppressWarnings("unchecked")
  private static Map<Long, Binding> bindings(HttpSession session) {
    Map<Long, Binding> bindings = (Map<Long, Binding>) session.getAttribute(BINDINGS);
    if (bindings == null) {
      bindings = new HashMap<>();
      session.setAttribute(BINDINGS, bindings);
    }
    return bindings;
  }

  private static String hash(String token) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static Actor actor(EditLockRepository.Lock lock) {
    return new Actor(Long.toString(lock.actorId()), lock.displayName());
  }

  private static ApiException conflict(String code, String message) {
    return new ApiException(HttpStatus.CONFLICT, code, message);
  }

  private record Binding(String hash, UUID editorId) implements Serializable {}
  public record Actor(String id, String displayName) {}
  public record View(boolean isLocked, Actor owner, UUID editorInstanceId, Instant expiresAt, Instant serverTime) {}
  /** 편집 창이 이후 요청에 사용할 토큰, 갱신 주기 및 서버 기준 만료 시각을 전달함. */
  public record Lease(String cityId, Actor owner, UUID editorInstanceId, String leaseToken,
                      Instant expiresAt, Instant serverTime, int heartbeatIntervalSeconds, int leaseDurationSeconds) {}
  public record Heartbeat(Instant expiresAt, Instant serverTime) {}
}
