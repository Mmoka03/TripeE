package com.tripee.backend.model.admin;

/** 관리자가 도시의 국가, 공개 상태 및 편집 대상 버전을 확인할 때 사용하는 응답 모델임. */
public final class CityModels {
  private CityModels() {}
  public record Country(String id, String code, String nameKo, String nameEn) {}
  /** 게시본, 편집 중인 초안과 독립적으로 게시된 안전정보의 버전을 구분해 전달함. */
  public record City(String id, Country country, String visibility, String nameKo, String nameEn,
      String publishedRevisionId, String draftRevisionId, String draftEditVersion,
      String publishedSafetyRevisionId) {}
}
