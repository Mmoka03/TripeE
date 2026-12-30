package com.tripee.backend.service.city;

/** 도시의 공개 단계와 공개 지도에 표시할 수 있는 상태를 정의함. */
public enum CityVisibility {
  HIDDEN, PREPARING, PUBLIC;

  /**
   * 준비 중이거나 공개된 도시만 지도 표시 대상으로 판정함.
   *
   * @return 공개 또는 준비 중 상태이면 {@code true}, 비공개이면 {@code false}
   */
  public boolean appearsOnPublicMap() {
    return this == PUBLIC || this == PREPARING;
  }
}
