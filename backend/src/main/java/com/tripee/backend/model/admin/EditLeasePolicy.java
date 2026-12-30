package com.tripee.backend.model.admin;

import java.time.Instant;

/** 도시 편집권의 갱신 주기와 마지막 갱신 시각을 기준으로 한 유효 기간을 정의함. */
public final class EditLeasePolicy {
  /** 편집 창이 연결을 확인하도록 서버가 안내하는 주기(초). */
  public static final int HEARTBEAT_INTERVAL_SECONDS = 60;
  /** 마지막 갱신 시각부터 편집권이 유효한 기간(초). */
  public static final int DURATION_SECONDS = 300;

  /** 편집권 획득과 갱신에서 동일한 시간 계산 규칙을 사용함. */
  private EditLeasePolicy() {}

  /**
   * 마지막으로 확인한 편집 신호에 유효 기간을 더해 만료 시각을 구함.
   *
   * @param heartbeat 마지막으로 편집 연결을 확인한 서버 시각
   * @return 이 시각부터 기존 토큰을 만료로 간주하는 경계 시각
   */
  public static Instant expiresAt(Instant heartbeat) {
    return heartbeat.plusSeconds(DURATION_SECONDS);
  }

  /**
   * 기존 만료 시각에서 역산한 마지막 갱신 시각과 현재 시각 중 늦은 쪽을 선택함.
   *
   * @param currentExpiry 저장된 현재 편집권 만료 시각
   * @param now 갱신 요청의 잠금을 획득한 서버 시각
   * @return 만료 시각 계산에 사용할 갱신 기준 시각. 기존 갱신 시각보다 앞서지 않음
   */
  public static Instant nextHeartbeat(Instant currentExpiry, Instant now) {
    // 서버 시각이 뒤로 이동해도 기존 편집권의 유효 시간을 줄이지 않는다.
    Instant previous = currentExpiry.minusSeconds(DURATION_SECONDS);
    return now.isAfter(previous) ? now : previous;
  }
}
