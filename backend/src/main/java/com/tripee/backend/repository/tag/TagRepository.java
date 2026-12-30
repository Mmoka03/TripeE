package com.tripee.backend.repository.tag;

import java.util.List;

/** 사용자에게 제공할 태그의 조회 범위를 정의함. */
public interface TagRepository {
  /** 검색과 분류에 사용할 활성 태그만 반환함. */
  List<PublicTag> listActive();
  /** 공개 태그의 식별자와 코드, 한국어 및 영어 표기를 전달함. */
  record PublicTag(String id, String code, String labelKo, String labelEn, boolean isActive) {}
}
