package com.tripee.backend.entity.tag;

import jakarta.persistence.*;

/** 태그 코드와 한영 표기, 공개 목록에 포함할지 판단하는 활성 상태를 매핑함. */
@Entity
@Table(name = "tag")
public class TagEntity {
  /** 초안과 게시 버전의 태그 연결에 사용하는 기본 키. */
  @Id private Long id;
  /** 표시 문구와 구분되는 태그의 고유 코드. */
  private String code;
  /** 태그 사전의 한국어 표시명. */
  @Column(name = "label_ko") private String labelKo;
  /** 영어 표시명으로 대소문자 차이만 있는 중복도 제한함. */
  @Column(name = "label_en") private String labelEn;
  /** 비활성화하면 신규 선택에서 제외하고 기존 버전의 연결은 유지함. */
  @Column(name = "is_active") private boolean active;
  /** JPA가 조회한 행을 필드에 직접 채울 때 사용하는 기본 생성자임. */
  protected TagEntity() {}

  /**
   * 도시 버전에서 선택한 태그를 참조할 때 사용함.
   *
   * @return 도시 버전과 연결할 태그 ID
   */
  public Long id() { return id; }

  /**
   * 표시 문구가 바뀌어도 같은 태그를 식별할 수 있도록 함.
   *
   * @return 표시 언어와 무관한 고유 태그 코드
   */
  public String code() { return code; }

  /**
   * 한국어 태그 선택지에 표시할 이름을 제공함.
   *
   * @return 한국어 태그 문구
   */
  public String labelKo() { return labelKo; }

  /**
   * 영문 태그 선택지에 표시할 이름을 제공함.
   *
   * @return 영어 태그 문구
   */
  public String labelEn() { return labelEn; }

  /**
   * 기존 연결을 보존하면서 새로 선택할 수 있는 태그를 구분함.
   *
   * @return 새로 선택할 수 있는 태그면 참
   */
  public boolean active() { return active; }
}
