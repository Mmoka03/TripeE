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

  public AdminDictionaryController(AdminDictionaryService dictionaries) {
    this.dictionaries = dictionaries;
  }

  /** 국가 식별자와 코드를 포함한 관리자용 국가 목록을 반환함. */
  @GetMapping("/api/v1/admin/countries")
  public Items<Country> countries() {
    return new Items<>(dictionaries.countries());
  }

  /** 태그 선택 시 활성 여부를 구분할 수 있도록 상태를 함께 반환함. */
  @GetMapping("/api/v1/admin/tags")
  public Items<Tag> tags() {
    return new Items<>(dictionaries.tags());
  }

  public record Items<T>(List<T> items) {}
}
