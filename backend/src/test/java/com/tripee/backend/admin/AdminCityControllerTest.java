package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.AdminCityService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class AdminCityControllerTest extends AdminHttpTestBase {
  @Test void anonymousUserCannotReadAdminCity() throws Exception {
    mvc.perform(get(CITY_PATH)).andExpect(problem(401,"AUTH_REQUIRED",CITY_PATH)); verifyNoInteractions(cities);
  }
  @Test void listForwardsFiltersAndReturnsCursorAndStringIds() throws Exception {
    when(cities.list("cursor",7,"교토","HIDDEN")).thenReturn(new AdminCityService.Page(List.of(city()),"next"));
    mvc.perform(auth(get(ROOT+"/cities").param("cursor","cursor").param("limit","7").param("q","교토").param("visibility","HIDDEN")))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].id").value(CITY))
        .andExpect(jsonPath("$.items[0].draftNameKo").value("교토"))
        .andExpect(jsonPath("$.items[0].draftNameEn").value("Kyoto"))
        .andExpect(jsonPath("$.items[0].draftEditVersion").value(VERSION)).andExpect(jsonPath("$.nextCursor").value("next"));
    verify(cities).list("cursor",7,"교토","HIDDEN");
  }
  @Test void defaultsAndEmptyPageArePreserved() throws Exception {
    when(cities.list(null,20,null,null)).thenReturn(new AdminCityService.Page(List.of(),null));
    mvc.perform(auth(get(ROOT+"/cities"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.nextCursor").isEmpty());
  }
  @Test void createAndFindExposeLocationAndEtag() throws Exception {
    var input=body("{\"countryId\":\"1\",\"nameKo\":null,\"nameEn\":null,\"coordinates\":null,\"tagline\":null}");
    when(cities.create(input,ACTOR)).thenReturn(new AdminCityService.Created(city(),"101"));
    mvc.perform(auth(post(ROOT+"/cities")).contentType("application/json").content(input.toString()))
        .andExpect(status().isCreated()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("Location",CITY_PATH)).andExpect(jsonPath("$.city.id").value(CITY)).andExpect(jsonPath("$.draftRevisionId").value("101"));
    verify(cities).create(input,ACTOR);
    when(cities.find(CITY)).thenReturn(new Versioned<>(city(),"\"city-v1\""));
    mvc.perform(auth(get(CITY_PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag","\"city-v1\""));
  }
  @Test void visibilityAndDeleteForwardSessionActorLeaseAndValidator() throws Exception {
    when(cities.changeVisibility(CITY,"HIDDEN",TOKEN,"\"city-v1\"",ACTOR,session)).thenReturn(new Versioned<>(city(),"\"city-v2\""));
    mvc.perform(lease(patch(CITY_PATH)).header("If-Match","\"city-v1\"").contentType("application/json").content("{\"visibility\":\"HIDDEN\"}"))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag","\"city-v2\""));
    verify(cities).changeVisibility(CITY,"HIDDEN",TOKEN,"\"city-v1\"",ACTOR,session);
    mvc.perform(lease(delete(CITY_PATH)).header("If-Match","\"city-v2\""))
        .andExpect(status().isNoContent()).andExpect(content().string(""));
    verify(cities).delete(CITY,TOKEN,"\"city-v2\"",ACTOR,session);
  }
  @ParameterizedTest @CsvSource({"404,CITY_NOT_FOUND","409,EDIT_LOCK_NOT_OWNED","412,RESOURCE_VERSION_MISMATCH","428,PRECONDITION_REQUIRED"})
  void serviceFailuresRemainProblemDetails(int status,String code) throws Exception {
    when(cities.changeVisibility(eq(CITY),eq("HIDDEN"),eq(TOKEN),isNull(),eq(ACTOR),same(session))).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"도시 변경 실패"));
    mvc.perform(lease(patch(CITY_PATH)).contentType("application/json").content("{\"visibility\":\"HIDDEN\"}")).andExpect(problem(status,code,CITY_PATH));
  }
}
