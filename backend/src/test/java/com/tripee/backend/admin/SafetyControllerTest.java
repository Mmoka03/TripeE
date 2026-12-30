package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/** 안전정보 전용 API의 버전 헤더와 독립 게시 오류 응답을 검증함. */
class SafetyControllerTest extends AdminHttpTestBase {
  static final String PATH=CITY_PATH+"/safety";
  /** 일반 편집권 없이 안전정보를 조회·게시할 수 있고 게시 요청의 If-Match와 응답의 ETag가 전달되는지 확인함. */
  @Test void readAndIndependentPublishNeedNoGeneralEditToken() throws Exception {
    Versioned<JsonNode> result = new Versioned<>(fixture("safety"),"\"safety-new\"");
    JsonNode input = body("{\"reviewState\":\"UNVERIFIED\",\"items\":[]}");
    when(safety.current(CITY_ID)).thenReturn(result);
    mvc.perform(auth(get(PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag",result.version())).andExpect(jsonPath("$.revisionId").value("5"));
    when(safety.publish(CITY_ID,ACTOR,"\"previous\"",input,session)).thenReturn(result);
    mvc.perform(auth(put(PATH)).header("If-Match","\"previous\"").contentType("application/json").content(input.toString()))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("ETag",result.version())).andExpect(jsonPath("$.items").isEmpty());
    verify(safety).publish(CITY_ID,ACTOR,"\"previous\"",input,session);verifyNoInteractions(locks,drafts);
  }
  /**
   * 독립 게시에서 입력, 도시 조회, 버전 검사가 실패하면 해당 상태와 안전정보 오류 코드가 유지되는지 확인함.
   *
   * @param status 독립 안전정보 게시 실패에 대응하는 HTTP 상태
   * @param code 응답에 기대하는 안전정보 오류 코드
   */
  @ParameterizedTest @CsvSource({"400,MALFORMED_REQUEST","404,CITY_NOT_FOUND","412,SAFETY_VERSION_MISMATCH","422,VALIDATION_FAILED","428,PRECONDITION_REQUIRED"})
  void safetyFailuresAreNotGeneralDraftErrors(int status,String code) throws Exception {
    when(safety.publish(eq(CITY_ID),eq(ACTOR),isNull(),any(),same(session))).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"안전정보 오류"));
    mvc.perform(auth(put(PATH)).contentType("application/json").content("{}" )).andExpect(problem(status,code,PATH));
  }
}
