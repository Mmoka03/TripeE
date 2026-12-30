package com.tripee.backend.service.admin;

import com.tripee.backend.model.admin.DictionaryModels.Country;
import com.tripee.backend.model.admin.DictionaryModels.Tag;
import com.tripee.backend.repository.admin.AdminDictionaryRepository;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 관리자용 국가 및 태그 조회를 담당하는 저장소를 연결함. */
@Service
@Profile("postgres")
public class AdminDictionaryServiceImpl implements AdminDictionaryService {
  private final AdminDictionaryRepository dictionaries;

  /**
   * 도시 등록과 편집에 쓰는 공통 기준 정보를 연결함.
   *
   * @param dictionaries 국가와 태그의 기준 정보 저장소
   */
  public AdminDictionaryServiceImpl(AdminDictionaryRepository dictionaries) {
    this.dictionaries = dictionaries;
  }

  /**
   * 도시 등록에 사용할 국가 코드와 한국어 및 영어 이름을 조회함.
   *
   * @return 국가 ID, 코드와 언어별 표시명을 담은 목록
   */
  public List<Country> countries() {
    return dictionaries.countries();
  }

  /**
   * 기존 초안에서 사용 중인 비활성 태그도 구분할 수 있도록 상태를 포함해 조회함.
   *
   * @return 태그 ID, 코드, 언어별 표시명과 활성 상태를 담은 목록
   */
  public List<Tag> tags() {
    return dictionaries.tags();
  }
}
