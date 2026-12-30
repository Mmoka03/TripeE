package com.tripee.backend.repository.tag;

import java.util.List;

/** 사용자에게 제공할 태그의 조회 범위를 정의함. */
public interface TagRepository {
  /**
   * 검색과 분류에 사용할 활성 태그만 반환함.
   *
   * @return 태그 ID 오름차순의 활성 태그 목록. 해당 항목이 없으면 빈 목록
   */
  List<PublicTag> listActive();
  /**
   * 공개 태그의 식별자와 코드, 한국어 및 영어 표기를 전달함.
   *
   * @param id 태그의 문자열 ID
   * @param code 언어에 관계없이 같은 태그를 식별할 코드
   * @param labelKo 한국어 표시명
   * @param labelEn 영어 표시명
   * @param isActive 공개 목록에서는 항상 참인 활성 여부
   */
  record PublicTag(String id, String code, String labelKo, String labelEn, boolean isActive) {}
}
