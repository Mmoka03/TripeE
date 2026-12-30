package com.tripee.backend.repository.admin;

import com.tripee.backend.model.admin.DictionaryModels.Country;
import com.tripee.backend.model.admin.DictionaryModels.Tag;
import java.util.List;

/** 관리자가 도시를 편집할 때 필요한 국가와 태그 기준 정보를 제공함. */
public interface AdminDictionaryRepository {
  /**
   * 등록된 국가의 코드와 한국어 및 영어 이름을 조회함.
   *
   * @return 국가 ID 오름차순으로 정렬한 국가 목록
   */
  List<Country> countries();
  /**
   * 기존 초안에서 비활성 태그도 식별할 수 있도록 활성 상태를 함께 조회함.
   *
   * @return 비활성 항목도 포함한 태그 ID 오름차순 목록
   */
  List<Tag> tags();
}
