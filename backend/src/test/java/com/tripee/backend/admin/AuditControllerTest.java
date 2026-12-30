package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.service.admin.AuditService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/** 관리자 감사 이력의 목록과 상세, 과거 도시 게시본을 조회하는 HTTP 응답을 검증함. */
class AuditControllerTest extends AdminHttpTestBase {
  static final String PATH=ROOT+"/audit-events";
  /** 도시의 현재 상태를 조회하지 않고 참조 ID와 커서로 삭제된 도시의 이력까지 요청할 수 있는지 확인함. */
  @Test void deletedCityFilterAndCursorDoNotRequireCurrentCityLookup() throws Exception {
    when(audit.list(CITY,"cursor",7)).thenReturn(new AuditService.Page(List.of(fixture("event")),"next"));
    mvc.perform(auth(get(PATH).param("cityRefId",CITY).param("cursor","cursor").param("limit","7")))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].cityRefId").value(CITY)).andExpect(jsonPath("$.nextCursor").value("next"));
    verify(audit).list(CITY,"cursor",7);verifyNoInteractions(cities);
  }
  /** 감사 상세에는 변경 전후 데이터가, 과거 게시본에는 당시 도시 정보가 포함되는지 확인함. */
  @Test void detailAndHistoricalPublicationPreserveSnapshots() throws Exception {
    when(audit.find("41")).thenReturn(fixture("auditDetail"));
    mvc.perform(auth(get(PATH+"/41"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.beforeData").isEmpty()).andExpect(jsonPath("$.afterData.city.id").value(CITY));
    when(audit.historicalPublication(CITY,"101")).thenReturn(fixture("history"));
    mvc.perform(auth(get(CITY_PATH+"/revisions/101"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.snapshot.city.id").value(CITY));
    verify(audit).historicalPublication(CITY,"101");
  }
  /** 조회 결과가 없으면 빈 목록을, 커서가 잘못되면 400 오류를 반환하는지 확인함. */
  @Test void emptyHistoryAndInvalidQueryRemainSeparate() throws Exception {
    when(audit.list(null,null,20)).thenReturn(new AuditService.Page(List.of(),null));
    mvc.perform(auth(get(PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isEmpty());
    when(audit.list(null,"bad",20)).thenThrow(new ApiException(HttpStatus.BAD_REQUEST,"INVALID_QUERY","이력 조건 오류"));
    mvc.perform(auth(get(PATH).param("cursor","bad"))).andExpect(problem(400,"INVALID_QUERY",PATH));
  }
  /**
   * 감사 이벤트와 과거 게시본을 찾을 수 없을 때 해당 요청 경로를 포함한 404 오류를 받는지 확인함.
   *
   * @param historical 참이면 과거 게시본, 거짓이면 감사 이벤트의 조회 실패를 검증함
   */
  @ParameterizedTest @ValueSource(booleans={false,true})
  void missingHistoryIs404(boolean historical) throws Exception {
    ApiException error = new ApiException(HttpStatus.NOT_FOUND,"RESOURCE_NOT_FOUND","이력 없음");
    String path=historical ? CITY_PATH+"/revisions/101" : PATH+"/41";
    if(historical) when(audit.historicalPublication(CITY,"101")).thenThrow(error);else when(audit.find("41")).thenThrow(error);
    mvc.perform(auth(get(path))).andExpect(problem(404,"RESOURCE_NOT_FOUND",path));
  }
}
