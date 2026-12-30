package com.tripee.backend.entity.city;

import jakarta.persistence.*;

/** 도시 목록과 관리자 국가 선택에 사용할 국가 코드와 한영 명칭을 매핑함. */
@Entity
@Table(name = "country")
public class CountryEntity {
  @Id private Long id;
  private String code;
  @Column(name = "name_ko") private String nameKo;
  @Column(name = "name_en") private String nameEn;
  protected CountryEntity() {}
  public Long id() { return id; }
  public String code() { return code; }
  public String nameKo() { return nameKo; }
  public String nameEn() { return nameEn; }
}
