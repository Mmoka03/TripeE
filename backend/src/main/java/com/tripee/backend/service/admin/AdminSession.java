package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpStatus;

/** 로그인한 관리자와 마지막 활동 시각을 보관하고 유휴 만료를 판정함. */
public final class AdminSession implements Serializable {
  public static final String ATTRIBUTE = AdminSession.class.getName();
  private final Actor admin;
  private Instant lastActivityAt;

  public AdminSession(String id, String displayName, Instant now) {
    this.admin = new Actor(id, displayName);
    this.lastActivityAt = now;
  }

  /** 마지막 활동에서 한 시간이 지난 시점부터 세션을 만료로 봄. */
  public synchronized boolean expired(Instant now) {
    return !now.isBefore(lastActivityAt.plus(Duration.ofHours(1)));
  }

  /** 잠금 대기 중 세션이 만료되거나 무효화될 수 있으므로 실제 작업 직전에 유효성을 재확인함. */
  public static void requireActive(HttpSession session, Instant now) {
    Object value;
    try {
      value = session == null ? null : session.getAttribute(ATTRIBUTE);
    } catch (IllegalStateException invalidated) {
      throw expiredSession();
    }
    if (!(value instanceof AdminSession state) || state.expired(now)) throw expiredSession();
  }

  /** 활동 요청일 때만 마지막 활동 시각을 앞으로 갱신하고 서버 시각과 만료 시각을 함께 반환함. */
  public synchronized View view(Instant now, boolean activity) {
    if (expired(now)) {
      throw expiredSession();
    }
    if (activity && now.isAfter(lastActivityAt)) lastActivityAt = now;
    return new View(admin, lastActivityAt, lastActivityAt.plus(Duration.ofHours(1)), now);
  }

  private static ApiException expiredSession() {
    return new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_EXPIRED", "세션이 만료되었습니다.");
  }

  public record Actor(String id, String displayName) implements Serializable {}
  public record View(Actor admin, Instant lastActivityAt, Instant idleExpiresAt, Instant serverTime) {}
}
