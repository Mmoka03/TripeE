package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.service.admin.ExperienceSuggestionService;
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
/** 경험 후보 추천 API가 초안의 기준 버전과 저장 여부, 출처 및 오류를 전달하는지 검증함. */
class ExperienceSuggestionControllerTest extends AdminHttpTestBase {
  static final String PATH=CITY_PATH+"/draft/experience-suggestions";
  /** 초안 서비스 호출 없이 기준 편집 버전, 미저장 상태, 추천 근거의 출처 ID와 검토 경고를 반환하는지 확인함. */
  @Test void suggestionIsVersionedAndExplicitlyNotPersisted() throws Exception {
    JsonNode input = body("{\"expectedRevisionId\":\"101\",\"expectedEditVersion\":\""+VERSION+"\",\"sources\":[{\"sourceDocumentId\":\"7\",\"text\":\"원문 본문\"}]}");
    when(suggestions.suggest(CITY_ID,ACTOR,TOKEN,session,input)).thenReturn(new ExperienceSuggestionService.Response("101",VERSION,false,List.of(new ExperienceSuggestionService.Experience("후보","본문",List.of("7"))),List.of("수동 검토 필요")));
    mvc.perform(lease(post(PATH)).contentType("application/json").content(input.toString())).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json"))
        .andExpect(jsonPath("$.basedOnEditVersion").value(VERSION)).andExpect(jsonPath("$.persisted").value(false))
        .andExpect(jsonPath("$.experiences[0].sourceDocumentIds[0]").value("7")).andExpect(jsonPath("$.warnings[0]").value("수동 검토 필요"));
    verify(suggestions).suggest(CITY_ID,ACTOR,TOKEN,session,input);verifyNoInteractions(drafts);
  }
  /**
   * 초안 버전 충돌, 입력 검증 실패와 AI 제공자 오류를 각각 409, 422, 502로 구별하는지 확인함.
   *
   * @param status 입력 오류나 추천 제공자 실패에 대응하는 HTTP 상태
   * @param code 추천 요청의 문제 상세 응답에 기대하는 오류 코드
   */
  @ParameterizedTest @CsvSource({"409,DRAFT_VERSION_MISMATCH","422,VALIDATION_FAILED","502,AI_UPSTREAM_ERROR"})
  void providerAndInputFailuresRemainProblemResponses(int status,String code) throws Exception {
    when(suggestions.suggest(eq(CITY_ID),eq(ACTOR),eq(TOKEN),same(session),any())).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"경험 후보 생성 실패"));
    mvc.perform(lease(post(PATH)).contentType("application/json").content("{}")).andExpect(problem(status,code,PATH));
  }
}
