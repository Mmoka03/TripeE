package com.tripee.backend.controller.admin;

import com.tripee.backend.model.admin.DictionaryModels.Country;
import com.tripee.backend.model.admin.DictionaryModels.Tag;
import com.tripee.backend.service.admin.AdminDictionaryService;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 도시 편집 화면에서 참조하는 국가와 태그 목록을 제공함. */
@RestController
@Profile("postgres")
public class AdminDictionaryController {
  private final AdminDictionaryService dictionaries;

  /**
   * 편집 화면에서 선택할 국가와 태그의 조회 경로를 구성함.
   *
   * @param dictionaries 도시 편집용 국가·태그 사전을 조회하는 서비스
   */
  public AdminDictionaryController(AdminDictionaryService dictionaries) {
    this.dictionaries = dictionaries;
  }

  /**
   * 새 도시의 소속 국가를 선택할 수 있도록 아직 지도에 표시할 도시가 없는 국가도 포함해 조회함.
   *
   * @return 국가 ID, 코드, 한국어·영어 이름을 담은 전체 국가 목록
   * @see "docs/backend/openapi-v1.json · listAdminCountries"
   */
  @GetMapping("/api/v1/admin/countries")
  public Items<Country> countries() {
    return new Items<>(dictionaries.countries());
  }

  /**
   * 기존 초안에 연결된 태그를 식별할 수 있도록 비활성 태그까지 조회함.
   * 새 태그를 선택할 때는 {@code isActive}가 참인 항목만 사용함.
   *
   * @return 태그 ID, 코드, 한영 표기와 활성 상태를 포함한 목록
   * @see "docs/backend/openapi-v1.json · listAdminTags"
   */
  @GetMapping("/api/v1/admin/tags")
  public Items<Tag> tags() {
    return new Items<>(dictionaries.tags());
  }

  /**
   * 관리자 사전을 공통 목록 형식으로 감싸 반환함.
   *
   * @param <T> 국가 또는 태그의 응답 타입
   * @param items 조회된 기준 정보. 항목이 없으면 빈 목록
   */
  public record Items<T>(List<T> items) {}
}
