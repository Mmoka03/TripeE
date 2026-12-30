package com.tripee.backend.model.admin;

/** 관리자가 도시의 국가, 공개 상태 및 편집 대상 버전을 확인할 때 사용하는 응답 모델임. */
public final class CityModels {
  /** 관리자 도시 응답에 쓰는 불변 레코드를 함께 정의함. */
  private CityModels() {}
  /**
   * 도시의 소속 국가를 별도 조회 없이 표시할 수 있도록 함께 제공함.
   *
   * @param id 도시 등록 시 참조하는 국가 ID 문자열
   * @param code 국가별 조회에 사용하는 대문자 두 자리 코드
   * @param nameKo 한국어 국가명
   * @param nameEn 영어 국가명
   */
  public record Country(String id, String code, String nameKo, String nameEn) {}
  /**
   * 게시본, 편집 중인 초안과 독립적으로 게시된 안전정보의 버전을 구분해 전달함.
   *
   * @param id 도시의 고유 ID 문자열
   * @param country 등록한 소속 국가 정보
   * @param visibility 현재 지도 노출 상태
   * @param nameKo 한국어 도시명. 미입력 시 {@code null}
   * @param nameEn 영어 도시명. 미입력 시 {@code null}
   * @param publishedRevisionId 현재 일반 게시본 ID. 게시 전에는 {@code null}
   * @param draftRevisionId 수정 중인 초안 ID. 없으면 {@code null}
   * @param draftEditVersion 같은 초안 내 저장 순서를 구분하는 버전. 초안이 없으면 {@code null}
   * @param publishedSafetyRevisionId 독립 게시로도 갱신되는 현재 안전정보 ID. 미게시 시 {@code null}
   */
  public record City(String id, Country country, String visibility, String nameKo, String nameEn,
      String publishedRevisionId, String draftRevisionId, String draftEditVersion,
      String publishedSafetyRevisionId) {}
}
