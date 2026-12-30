package com.tripee.backend.admin;
import com.tripee.backend.model.admin.DictionaryModels.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/** 관리자 편집 화면에 필요한 국가와 태그 목록의 응답 형식을 검증함. */
class AdminDictionaryControllerTest extends AdminHttpTestBase {
  /** 국가 ID가 문자열로 전달되고 비활성 태그도 활성 여부와 함께 포함되는지 확인함. */
  @Test void countriesAndInactiveAdminTagsRemainDistinctFromPublicDictionary() throws Exception {
    when(dictionaries.countries()).thenReturn(List.of(new Country(AdminMockFixtures.CITY,"JP","일본","Japan")));
    when(dictionaries.tags()).thenReturn(List.of(new Tag("2","OLD","비활성","Inactive",false)));
    mvc.perform(auth(get(ROOT+"/countries"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].id").value(AdminMockFixtures.CITY));
    mvc.perform(auth(get(ROOT+"/tags"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].isActive").value(false));
    verify(dictionaries).countries();verify(dictionaries).tags();
  }
  /** 등록된 국가나 태그가 없으면 각각 빈 배열로 응답하는지 확인함. */
  @Test void emptyDictionaryUsesArrayRatherThanNull() throws Exception {
    when(dictionaries.countries()).thenReturn(List.of());when(dictionaries.tags()).thenReturn(List.of());
    mvc.perform(auth(get(ROOT+"/countries"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isArray()).andExpect(jsonPath("$.items").isEmpty());
    mvc.perform(auth(get(ROOT+"/tags"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isArray()).andExpect(jsonPath("$.items").isEmpty());
  }
}
