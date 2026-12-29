package com.tripee.backend.model.admin;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class CityModels {
  private CityModels() {}
  public record Country(String id, String code, String nameKo, String nameEn) {}
  public record Coordinates(BigDecimal latitude, BigDecimal longitude) {
    // PostgreSQL numeric(9,6)과 동일하게 음수의 중간값도 0에서 먼 쪽으로 반올림함.
    public static Coordinates stored(BigDecimal latitude, BigDecimal longitude) {
      return latitude == null ? null : new Coordinates(latitude.setScale(6, RoundingMode.HALF_UP),
          longitude.setScale(6, RoundingMode.HALF_UP));
    }
  }
  public record Duplicate(String id, String nameKo, String nameEn, String visibility, Coordinates coordinates,
                          boolean nameMatch, boolean coordinateMatch) {}
  public record City(String id, Country country, String visibility, String nameKo, String nameEn, Coordinates coordinates,
      String publishedRevisionId, String draftRevisionId, String draftEditVersion,
      String publishedSafetyRevisionId, String draftNameKo, String draftNameEn) {}
}
