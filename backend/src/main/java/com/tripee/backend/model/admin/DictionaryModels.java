package com.tripee.backend.model.admin;

/** 관리자 편집에 사용할 국가와 태그의 식별 정보 및 표시 정보를 정의함. */
public final class DictionaryModels {
  private DictionaryModels() {}
  public record Country(String id, String code, String nameKo, String nameEn) {}
  public record Tag(String id, String code, String labelKo, String labelEn, boolean isActive) {}
}
