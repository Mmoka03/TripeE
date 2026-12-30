package com.tripee.backend.service.tag;

import com.tripee.backend.repository.tag.TagRepository.PublicTag;
import java.util.List;

/** 공개 화면에서 제공할 태그의 조회 계약을 정의함. */
public interface TagService {
  /**
   * 사용자가 선택할 수 있는 활성 태그 목록만 반환함.
   *
   * @return 공개 사전의 활성 태그 목록, 활성 항목이 없으면 빈 목록
   */
  List<PublicTag> listActive();
}
