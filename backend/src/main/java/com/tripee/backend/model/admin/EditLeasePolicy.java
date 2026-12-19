package com.tripee.backend.model.admin;

import java.time.Instant;

public final class EditLeasePolicy {
  public static final int HEARTBEAT_INTERVAL_SECONDS = 60;
  public static final int DURATION_SECONDS = 300;

  private EditLeasePolicy() {}

  public static Instant expiresAt(Instant heartbeat) {
    return heartbeat.plusSeconds(DURATION_SECONDS);
  }

  public static Instant nextHeartbeat(Instant currentExpiry, Instant now) {
    // 서버 시각이 뒤로 이동해도 기존 편집권의 유효 시간을 줄이지 않는다.
    Instant previous = currentExpiry.minusSeconds(DURATION_SECONDS);
    return now.isAfter(previous) ? now : previous;
  }
}
