package com.tripee.backend.model.admin;

import java.time.Instant;

/** 도시 편집권의 갱신 주기와 마지막 갱신 시각을 기준으로 한 유효 기간을 정의함. */
public final class EditLeasePolicy {
  public static final int HEARTBEAT_INTERVAL_SECONDS = 60;
  public static final int DURATION_SECONDS = 300;

  private EditLeasePolicy() {}

  /** 마지막으로 확인한 편집 신호에 유효 기간을 더해 만료 시각을 구함. */
  public static Instant expiresAt(Instant heartbeat) {
    return heartbeat.plusSeconds(DURATION_SECONDS);
  }

  /** 기존 만료 시각에서 역산한 마지막 갱신 시각과 현재 시각 중 늦은 쪽을 선택함. */
  public static Instant nextHeartbeat(Instant currentExpiry, Instant now) {
    // 서버 시각이 뒤로 이동해도 기존 편집권의 유효 시간을 줄이지 않는다.
    Instant previous = currentExpiry.minusSeconds(DURATION_SECONDS);
    return now.isAfter(previous) ? now : previous;
  }
}
