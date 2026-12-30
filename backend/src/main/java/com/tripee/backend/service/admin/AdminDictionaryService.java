package com.tripee.backend.service.admin;

import com.tripee.backend.model.admin.DictionaryModels.Country;
import com.tripee.backend.model.admin.DictionaryModels.Tag;
import java.util.List;

/** 도시 편집에 참조할 국가와 태그의 조회 계약을 정의함. */
public interface AdminDictionaryService {
  /** 도시 등록 시 국가 ID를 선택할 수 있도록 국가 목록을 제공함. */
  List<Country> countries();
  /** 기존 태그의 활성 여부를 확인할 수 있도록 상태를 함께 제공함. */
  List<Tag> tags();
}
