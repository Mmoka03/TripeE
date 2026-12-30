package com.tripee.backend.service.admin;

import com.tripee.backend.common.exception.ApiException;
import jakarta.servlet.http.HttpSession;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpStatus;

/** 로그인한 관리자와 마지막 활동 시각을 보관하고 유휴 만료를 판정함. */
public final class AdminSession implements Serializable {
  /** 요청 필터와 편집권 서비스가 같은 로그인 상태를 읽는 HTTP 세션 속성 키임. */
  public static final String ATTRIBUTE = AdminSession.class.getName();
  private final Actor admin;
  /** 관리자의 실제 활동을 기준으로 갱신함. 단순 세션 조회나 편집권 갱신으로는 연장하지 않음. */
  private Instant lastActivityAt;

  /**
   * 로그인 시점부터 유휴 시간을 계산하도록 관리자 정보를 초기화함.
   *
   * @param id 인증된 관리자 ID
   * @param displayName 화면에 표시할 관리자 이름
   * @param now 인증에 성공한 서버 시각
   */
  public AdminSession(String id, String displayName, Instant now) {
    this.admin = new Actor(id, displayName);
    this.lastActivityAt = now;
  }

  /**
   * 마지막 활동에서 한 시간이 지난 시점부터 세션을 만료로 봄.
   *
   * @param now 서버에서 확인한 현재 시각
   * @return 마지막 활동 후 한 시간 이상 경과했으면 {@code true}
   */
  public synchronized boolean expired(Instant now) {
    return !now.isBefore(lastActivityAt.plus(Duration.ofHours(1)));
  }

  /**
   * 잠금 대기 중 세션이 만료되거나 무효화될 수 있으므로 실제 작업 직전에 유효성을 재확인함.
   *
   * @param session 유효성을 확인할 HTTP 세션, 세션이 없으면 {@code null}
   * @param now 서버에서 확인한 현재 시각
   * @throws ApiException 세션 부재, 무효화 또는 유휴 시간 만료로 재인증이 필요한 경우
   */
  public static void requireActive(HttpSession session, Instant now) {
    Object value;
    try {
      value = session == null ? null : session.getAttribute(ATTRIBUTE);
    } catch (IllegalStateException invalidated) {
      throw expiredSession();
    }
    if (!(value instanceof AdminSession state) || state.expired(now)) throw expiredSession();
  }

  /**
   * 활동 요청일 때만 마지막 활동 시각을 앞으로 갱신하고 서버 시각과 만료 시각을 함께 반환함.
   *
   * @param now 서버에서 확인한 현재 시각
   * @param activity 실제 입력·클릭·이동을 보고한 경우에만 {@code true}
   * @return 관리자와 마지막 활동, 유휴 만료 및 현재 서버 시각
   * @throws ApiException 이미 만료되어 조회나 갱신이 불가능한 경우
   */
  public synchronized View view(Instant now, boolean activity) {
    if (expired(now)) {
      throw expiredSession();
    }
    if (activity && now.isAfter(lastActivityAt)) lastActivityAt = now;
    return new View(admin, lastActivityAt, lastActivityAt.plus(Duration.ofHours(1)), now);
  }

  /**
   * 무효화와 유휴 만료를 같은 인증 오류로 처리함.
   *
   * @return 재로그인이 필요함을 알리는 401 예외
   */
  private static ApiException expiredSession() {
    return new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_EXPIRED", "세션이 만료되었습니다.");
  }

  /**
   * 세션 응답에 노출할 관리자 식별 정보를 제한함.
   *
   * @param id 로그인한 관리자의 문자열 ID
   * @param displayName 화면에 표시할 관리자 이름
   */
  public record Actor(String id, String displayName) implements Serializable {}
  /**
   * 클라이언트가 서버 시각을 기준으로 남은 유휴 시간을 판단할 수 있게 함.
   *
   * @param admin 인증된 관리자
   * @param lastActivityAt 로그인 또는 마지막 실제 활동을 반영한 시각
   * @param idleExpiresAt 추가 활동이 없을 때의 만료 시각
   * @param serverTime 응답의 기준이 된 서버 시각
   */
  public record View(Actor admin, Instant lastActivityAt, Instant idleExpiresAt, Instant serverTime) {}
}
