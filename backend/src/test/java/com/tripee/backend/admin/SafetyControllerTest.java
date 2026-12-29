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
class SafetyControllerTest extends AdminHttpTestBase {
  static final String PATH=CITY_PATH+"/safety";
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
  @ParameterizedTest @CsvSource({"400,MALFORMED_REQUEST","404,CITY_NOT_FOUND","412,SAFETY_VERSION_MISMATCH","422,VALIDATION_FAILED","428,PRECONDITION_REQUIRED"})
  void safetyFailuresAreNotGeneralDraftErrors(int status,String code) throws Exception {
    when(safety.publish(eq(CITY_ID),eq(ACTOR),isNull(),any(),same(session))).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"안전정보 오류"));
    mvc.perform(auth(put(PATH)).contentType("application/json").content("{}" )).andExpect(problem(status,code,PATH));
  }
}
