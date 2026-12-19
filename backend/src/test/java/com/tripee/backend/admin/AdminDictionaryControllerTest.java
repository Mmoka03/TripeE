package com.tripee.backend.admin;
import com.tripee.backend.model.admin.DictionaryModels.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class AdminDictionaryControllerTest extends AdminHttpTestBase {
  @Test void countriesAndInactiveAdminTagsRemainDistinctFromPublicDictionary() throws Exception {
    when(dictionaries.countries()).thenReturn(List.of(new Country(AdminMockFixtures.CITY,"JP","일본","Japan")));
    when(dictionaries.tags()).thenReturn(List.of(new Tag("2","OLD","비활성","Inactive",false)));
    mvc.perform(auth(get(ROOT+"/countries"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].id").value(AdminMockFixtures.CITY));
    mvc.perform(auth(get(ROOT+"/tags"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].isActive").value(false));
    verify(dictionaries).countries();verify(dictionaries).tags();
  }
  @Test void emptyDictionaryUsesArrayRatherThanNull() throws Exception {
    when(dictionaries.countries()).thenReturn(List.of());when(dictionaries.tags()).thenReturn(List.of());
    mvc.perform(auth(get(ROOT+"/countries"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isArray()).andExpect(jsonPath("$.items").isEmpty());
    mvc.perform(auth(get(ROOT+"/tags"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isArray()).andExpect(jsonPath("$.items").isEmpty());
  }
}
