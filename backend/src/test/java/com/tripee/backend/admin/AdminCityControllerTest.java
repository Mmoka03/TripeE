package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.service.admin.AdminCityService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/** 관리자 도시 API가 검색 조건과 편집 권한 정보를 전달하고 버전과 오류를 응답하는 방식을 검증함. */
class AdminCityControllerTest extends AdminHttpTestBase {
  /** 익명 사용자의 도시 조회를 서비스 호출 전에 401로 차단하는지 확인함. */
  @Test void anonymousUserCannotReadAdminCity() throws Exception {
    mvc.perform(get(CITY_PATH)).andExpect(problem(401,"AUTH_REQUIRED",CITY_PATH)); verifyNoInteractions(cities);
  }
  /** 목록 검색 조건을 서비스에 전달하고 응답에 다음 커서와 문자열 형식의 도시 ID 및 편집 버전을 포함하는지 확인함. */
  @Test void listForwardsFiltersAndReturnsCursorAndStringIds() throws Exception {
    when(cities.list("cursor",7,"교토","HIDDEN")).thenReturn(new AdminCityService.Page(List.of(city()),"next"));
    mvc.perform(auth(get(ROOT+"/cities").param("cursor","cursor").param("limit","7").param("q","교토").param("visibility","HIDDEN")))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].id").value(CITY))
        .andExpect(jsonPath("$.items[0].draftEditVersion").value(VERSION)).andExpect(jsonPath("$.nextCursor").value("next"));
    verify(cities).list("cursor",7,"교토","HIDDEN");
  }
  /** 조회 조건을 생략하면 기본 20건을 요청하고 결과가 없을 때 빈 목록과 비어 있는 커서를 반환하는지 확인함. */
  @Test void defaultsAndEmptyPageArePreserved() throws Exception {
    when(cities.list(null,20,null,null)).thenReturn(new AdminCityService.Page(List.of(),null));
    mvc.perform(auth(get(ROOT+"/cities"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.nextCursor").isEmpty());
  }
  /** 도시 생성 응답에 새 주소와 초안 ID가 포함되고 상세 조회에서 ETag를 제공하는지 확인함. */
  @Test void createAndFindExposeLocationAndEtag() throws Exception {
    JsonNode input = body("{\"countryId\":\"1\",\"nameKo\":null,\"nameEn\":null,\"coordinates\":null,\"tagline\":null}");
    when(cities.create(input,ACTOR)).thenReturn(new AdminCityService.Created(city(),"101"));
    mvc.perform(auth(post(ROOT+"/cities")).contentType("application/json").content(input.toString()))
        .andExpect(status().isCreated()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("Location",CITY_PATH)).andExpect(jsonPath("$.city.id").value(CITY)).andExpect(jsonPath("$.draftRevisionId").value("101"));
    verify(cities).create(input,ACTOR);
    when(cities.find(CITY)).thenReturn(new Versioned<>(city(),"\"city-v1\""));
    mvc.perform(auth(get(CITY_PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag","\"city-v1\""));
  }
  /** 공개 상태 변경과 삭제에 세션과 관리자 ID, 잠금 토큰, If-Match를 전달하고 상태 변경 후 새 ETag를 반환하는지 확인함. */
  @Test void visibilityAndDeleteForwardSessionActorLeaseAndValidator() throws Exception {
    when(cities.changeVisibility(CITY,"HIDDEN",TOKEN,"\"city-v1\"",ACTOR,session)).thenReturn(new Versioned<>(city(),"\"city-v2\""));
    mvc.perform(lease(patch(CITY_PATH)).header("If-Match","\"city-v1\"").contentType("application/json").content("{\"visibility\":\"HIDDEN\"}"))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag","\"city-v2\""));
    verify(cities).changeVisibility(CITY,"HIDDEN",TOKEN,"\"city-v1\"",ACTOR,session);
    mvc.perform(lease(delete(CITY_PATH)).header("If-Match","\"city-v2\""))
        .andExpect(status().isNoContent()).andExpect(content().string(""));
    verify(cities).delete(CITY,TOKEN,"\"city-v2\"",ACTOR,session);
  }
  /**
   * 도시 상태 변경 실패 시 서비스의 HTTP 상태와 오류 코드가 문제 상세 응답에 유지되는지 확인함.
   *
   * @param status 공개 상태 변경 실패 시 기대하는 HTTP 상태
   * @param code 예외와 응답에서 일치해야 하는 도시 변경 오류 코드
   */
  @ParameterizedTest @CsvSource({"404,CITY_NOT_FOUND","409,EDIT_LOCK_NOT_OWNED","412,RESOURCE_VERSION_MISMATCH","428,PRECONDITION_REQUIRED"})
  void serviceFailuresRemainProblemDetails(int status,String code) throws Exception {
    when(cities.changeVisibility(eq(CITY),eq("HIDDEN"),eq(TOKEN),isNull(),eq(ACTOR),same(session))).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"도시 변경 실패"));
    mvc.perform(lease(patch(CITY_PATH)).contentType("application/json").content("{\"visibility\":\"HIDDEN\"}")).andExpect(problem(status,code,CITY_PATH));
  }
}
