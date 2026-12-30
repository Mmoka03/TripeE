package com.tripee.backend.entity.city;

import jakarta.persistence.*;

/** 도시 목록과 관리자 국가 선택에 사용할 국가 코드와 한영 명칭을 매핑함. */
@Entity
@Table(name = "country")
public class CountryEntity {
  /** 도시 등록과 국가별 안전정보 연결에 사용하는 내부 국가 ID. */
  @Id private Long id;
  /** 지도 조회와 국가별 경로에 사용하는 두 자리 영문 대문자 코드. */
  private String code;
  /** 도시 목록과 국가 검색에 사용하는 한국어 국가명. */
  @Column(name = "name_ko") private String nameKo;
  /** 영문 검색과 국가 표시에 사용하는 영어 국가명. */
  @Column(name = "name_en") private String nameEn;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected CountryEntity() {}

  /**
   * 도시와 소속 국가를 연결할 때 사용함.
   *
   * @return 도시 등록 요청에 사용할 국가 ID
   */
  public Long id() { return id; }

  /**
   * 표시 언어가 바뀌어도 같은 국가를 지정할 수 있도록 함.
   *
   * @return 지도에서 국가를 지정할 두 자리 코드
   */
  public String code() { return code; }

  /**
   * 한국어로 국가를 검색하거나 표시할 때 사용함.
   *
   * @return 국가의 한국어 표시명
   */
  public String nameKo() { return nameKo; }

  /**
   * 영문 국가명으로 검색하거나 표시할 때 사용함.
   *
   * @return 국가의 영어 표시명
   */
  public String nameEn() { return nameEn; }
}
