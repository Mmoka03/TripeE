package com.tripee.backend.model.admin;

/** 관리자 편집에 사용할 국가와 태그의 식별 정보 및 표시 정보를 정의함. */
public final class DictionaryModels {
  /** 도시 편집용 기준 정보의 응답 타입을 묶어 정의함. */
  private DictionaryModels() {}
  /**
   * 아직 도시를 등록하지 않은 국가도 선택할 수 있게 제공하는 기준 정보임.
   *
   * @param id 도시 등록 시 참조하는 국가 ID 문자열
   * @param code 국가별 조회에 사용하는 대문자 두 자리 코드
   * @param nameKo 한국어 국가명
   * @param nameEn 영어 국가명
   */
  public record Country(String id, String code, String nameKo, String nameEn) {}
  /**
   * 기존 초안의 태그와 새로 선택할 수 있는 태그를 함께 표현함.
   *
   * @param id 초안의 {@code tagIds}에 넣을 태그 ID 문자열
   * @param code 표시 언어와 무관하게 사용하는 태그 코드
   * @param labelKo 한국어 표시명
   * @param labelEn 영어 표시명
   * @param isActive 참일 때만 새로 선택할 수 있으며 기존 연결은 비활성화 후에도 식별 가능
   */
  public record Tag(String id, String code, String labelKo, String labelEn, boolean isActive) {}
}
