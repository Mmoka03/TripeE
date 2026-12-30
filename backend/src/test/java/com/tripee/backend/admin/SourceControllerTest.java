package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.repository.admin.SourceRepository.Source;
import com.tripee.backend.service.admin.SourceService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/** 관리자 출처 문서 API의 조회 조건, 등록 위치와 오류 응답 형식을 검증함. */
class SourceControllerTest extends AdminHttpTestBase {
  static final String PATH=ROOT+"/source-documents";
  /** 출처 검색 조건과 다음 커서가 전달되고 상세 URL과 등록된 문서의 위치가 응답에 담기는지 확인함. */
  @Test void listReadAndRegisterExposeMetadataAndLocation() throws Exception {
    Source source = new JsonMapper().treeToValue(fixture("source"),Source.class);
    when(sources.list("cursor",7,"원문")).thenReturn(new SourceService.Page(List.of(source),"next"));
    mvc.perform(auth(get(PATH).param("cursor","cursor").param("limit","7").param("q","원문")))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].id").value("7")).andExpect(jsonPath("$.nextCursor").value("next"));
    verify(sources).list("cursor",7,"원문");
    when(sources.find("7")).thenReturn(source);
    mvc.perform(auth(get(PATH+"/7"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.url").value(source.url()));verify(sources).find("7");
    JsonNode input = body("{\"url\":\"https://example.com/source\",\"title\":\"검수 자료\",\"publisher\":null}");
    when(sources.create(input)).thenReturn(source);
    mvc.perform(auth(post(PATH)).contentType("application/json").content(input.toString()))
        .andExpect(status().isCreated()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("Location",PATH+"/7"));verify(sources).create(input);
  }
  /** 검색 조건이 없으면 기본 20건을 요청하고 결과가 없을 때 빈 목록과 다음 커서 없음을 반환하는지 확인함. */
  @Test void defaultSearchMayBeEmpty() throws Exception {
    when(sources.list(null,20,null)).thenReturn(new SourceService.Page(List.of(),null));
    mvc.perform(auth(get(PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.nextCursor").isEmpty());
  }
  /** 등록되지 않은 문서 조회 시 요청 경로와 함께 리소스 없음 오류를 반환하는지 확인함. */
  @Test void missingSourceRetainsNotFoundProblem() throws Exception {
    when(sources.find("7")).thenThrow(new ApiException(HttpStatus.NOT_FOUND,"RESOURCE_NOT_FOUND","출처 없음"));
    mvc.perform(auth(get(PATH+"/7"))).andExpect(problem(404,"RESOURCE_NOT_FOUND",PATH+"/7"));
  }
  /** 서비스가 검색 커서를 거절하면 조회 조건 오류와 상태 코드 400을 그대로 응답하는지 확인함. */
  @Test void serviceRejectsInvalidQueryAtItsOwnLayer() throws Exception {
    when(sources.list("bad",20,null)).thenThrow(new ApiException(HttpStatus.BAD_REQUEST,"INVALID_QUERY","조회 조건 오류"));
    mvc.perform(auth(get(PATH).param("cursor","bad"))).andExpect(problem(400,"INVALID_QUERY",PATH));
  }
  /**
   * 등록 요청의 형식 오류와 값 검증 오류가 각각 400과 422로 구분되는지 확인함.
   *
   * @param status 출처 등록 요청의 형식과 값 오류에 따라 기대하는 HTTP 상태
   * @param code 문제 상세 본문에 포함될 오류 코드
   */
  @ParameterizedTest @CsvSource({"400,MALFORMED_REQUEST","422,VALIDATION_FAILED"})
  void registrationFailuresPreserveProblemContract(int status,String code) throws Exception {
    when(sources.create(any())).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"출처 입력 오류"));
    mvc.perform(auth(post(PATH)).contentType("application/json").content("{}")).andExpect(problem(status,code,PATH));
  }
}
