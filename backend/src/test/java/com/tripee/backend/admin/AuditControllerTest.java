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
class AuditControllerTest extends AdminHttpTestBase {
  static final String PATH=ROOT+"/audit-events";
  @Test void deletedCityFilterAndCursorDoNotRequireCurrentCityLookup() throws Exception {
    when(audit.list(CITY,"cursor",7)).thenReturn(new AuditService.Page(List.of(fixture("event")),"next"));
    mvc.perform(auth(get(PATH).param("cityRefId",CITY).param("cursor","cursor").param("limit","7")))
        .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items[0].cityRefId").value(CITY))
        .andExpect(jsonPath("$.items[0].cityName").value("교토")).andExpect(jsonPath("$.nextCursor").value("next"));
    verify(audit).list(CITY,"cursor",7);verifyNoInteractions(cities);
  }
  @Test void detailAndHistoricalPublicationPreserveSnapshots() throws Exception {
    when(audit.find("41")).thenReturn(fixture("auditDetail"));
    mvc.perform(auth(get(PATH+"/41"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json"))
        .andExpect(jsonPath("$.cityName").value("교토")).andExpect(jsonPath("$.beforeData").isEmpty()).andExpect(jsonPath("$.afterData.city.id").value(CITY));
    when(audit.historicalPublication(CITY,"101")).thenReturn(fixture("history"));
    mvc.perform(auth(get(CITY_PATH+"/revisions/101"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.snapshot.city.id").value(CITY));
    verify(audit).historicalPublication(CITY,"101");
  }
  @Test void emptyHistoryAndInvalidQueryRemainSeparate() throws Exception {
    when(audit.list(null,null,20)).thenReturn(new AuditService.Page(List.of(),null));
    mvc.perform(auth(get(PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.items").isEmpty());
    when(audit.list(null,"bad",20)).thenThrow(new ApiException(HttpStatus.BAD_REQUEST,"INVALID_QUERY","이력 조건 오류"));
    mvc.perform(auth(get(PATH).param("cursor","bad"))).andExpect(problem(400,"INVALID_QUERY",PATH));
  }
  @ParameterizedTest @ValueSource(booleans={false,true})
  void missingHistoryIs404(boolean historical) throws Exception {
    var error=new ApiException(HttpStatus.NOT_FOUND,"RESOURCE_NOT_FOUND","이력 없음");
    String path=historical ? CITY_PATH+"/revisions/101" : PATH+"/41";
    if(historical) when(audit.historicalPublication(CITY,"101")).thenThrow(error);else when(audit.find("41")).thenThrow(error);
    mvc.perform(auth(get(path))).andExpect(problem(404,"RESOURCE_NOT_FOUND",path));
  }
}
