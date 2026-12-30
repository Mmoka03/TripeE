package com.tripee.backend.admin;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.service.admin.EditLockService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.test.web.servlet.MvcResult;
import static com.tripee.backend.admin.AdminMockFixtures.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/** 도시 편집 잠금 API의 소유 정보 전달, 토큰 노출 범위와 요청 오류 처리를 검증함. */
class EditLockControllerTest extends AdminHttpTestBase {
  static final String PATH=CITY_PATH+"/edit-lock";
  /** 익명 사용자의 잠금 상태 조회를 서비스 호출 전에 차단하는지 확인함. */
  @Test void anonymousUserCannotInspectLocks() throws Exception {
    mvc.perform(get(PATH)).andExpect(problem(401,"AUTH_REQUIRED",PATH));verifyNoInteractions(locks);
  }
  /** 잠금 조회에는 토큰을 노출하지 않고 획득 시에는 토큰과 갱신 주기, 유효 시간을 제공하는지 확인함. */
  @Test void viewAndAcquireReturnLeaseMetadataWithoutDisclosingTokenInView() throws Exception {
    UUID editor = UUID.fromString("9e76f425-33e8-4b44-aed8-608ae77600f0");
    var actor = new EditLockService.Actor("3","테스트 관리자");
    when(locks.view(CITY_ID)).thenReturn(new EditLockService.View(true,actor,editor,NOW.plusSeconds(300),NOW));
    mvc.perform(auth(get(PATH))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.owner.id").value("3")).andExpect(jsonPath("$.expiresAt").value(NOW.plusSeconds(300).toString())).andExpect(jsonPath("$.leaseToken").doesNotExist());
    when(locks.acquire(CITY_ID,ACTOR,editor,session)).thenReturn(new EditLockService.Lease(CITY,actor,editor,TOKEN,NOW.plusSeconds(300),NOW,60,300));
    mvc.perform(auth(post(PATH)).contentType("application/json").content("{\"editorInstanceId\":\""+editor+"\"}"))
        .andExpect(status().isCreated()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(header().string("Location",PATH)).andExpect(jsonPath("$.leaseToken").value(TOKEN)).andExpect(jsonPath("$.heartbeatIntervalSeconds").value(60)).andExpect(jsonPath("$.leaseDurationSeconds").value(300));
    verify(locks).acquire(CITY_ID,ACTOR,editor,session);
  }
  /** 잠금 갱신과 해제에 관리자 ID와 토큰, 세션을 전달하고 갱신 시 서버 시각을 반환하는지 확인함. */
  @Test void renewAndReleaseForwardOwnershipContext() throws Exception {
    when(locks.heartbeat(CITY_ID,ACTOR,TOKEN,session)).thenReturn(new EditLockService.Heartbeat(NOW.plusSeconds(300),NOW));
    mvc.perform(lease(post(PATH+"/heartbeats"))).andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith("application/json")).andExpect(jsonPath("$.serverTime").value(NOW.toString()));verify(locks).heartbeat(CITY_ID,ACTOR,TOKEN,session);
    mvc.perform(lease(delete(PATH))).andExpect(status().isNoContent()).andExpect(content().string(""));verify(locks).release(CITY_ID,ACTOR,TOKEN,session);
  }
  /**
   * 편집기 인스턴스 ID가 없거나 UUID 형식이 아니면 잠금 획득 요청을 서비스 호출 전에 거부하는지 확인함.
   *
   * @param body 편집 창 ID가 누락됐거나 올바른 UUID가 아닌 요청 본문
   */
  @ParameterizedTest @ValueSource(strings={"{}","{\"editorInstanceId\":null}","{\"editorInstanceId\":\"bad\"}"})
  void rejectsInvalidEditorBeforeService(String body) throws Exception {
    mvc.perform(auth(post(PATH)).contentType("application/json").content(body)).andExpect(problem(400,"MALFORMED_REQUEST",PATH));verifyNoInteractions(locks);
  }
  /**
   * 갱신 중 잠금 충돌과 세션 만료가 발생하면 원인별 HTTP 상태와 오류 코드가 전달되는지 확인함.
   *
   * @param status 잠금 갱신 실패 시 기대하는 HTTP 상태
   * @param code 편집권 충돌과 세션 만료를 구별할 오류 코드
   */
  @ParameterizedTest @CsvSource({"409,EDIT_LOCK_HELD","409,EDIT_LOCK_NOT_OWNED","409,EDIT_LOCK_EXPIRED","401,SESSION_EXPIRED"})
  void leaseErrorsReachClient(int status,String code) throws Exception {
    when(locks.heartbeat(CITY_ID,ACTOR,TOKEN,session)).thenThrow(new ApiException(HttpStatus.valueOf(status),code,"편집권 오류"));
    mvc.perform(lease(post(PATH+"/heartbeats"))).andExpect(problem(status,code,PATH+"/heartbeats"));
  }

  /** 잠금 재개 요청에서 인증, CSRF 토큰 또는 편집기 식별 정보가 누락되면 각 단계에서 차단되는지 확인함. */
  @Test
  void resumptionRequiresAuthenticationCsrfAndBothEditorIds() throws Exception {
    String path = "/api/v1/admin/cities/1/edit-lock/resumptions";
    String body = "{\"expectedEditorInstanceId\":\"a02e4914-4896-48b5-ac85-33758c4b6c32\",\"editorInstanceId\":\"f1054aa7-1f05-4b2b-9a88-0355a2836a93\"}";
    MvcResult csrfResult = mvc.perform(get("/api/v1/admin/csrf")).andExpect(status().isOk()).andReturn();
    MockHttpSession session = (MockHttpSession) csrfResult.getRequest().getSession(false);
    String token = new tools.jackson.databind.json.JsonMapper().readTree(csrfResult.getResponse().getContentAsByteArray()).get("token").asString();
    mvc.perform(post(path).session(session).header("X-CSRF-TOKEN", token).contentType("application/json").content(body))
        .andExpect(status().isUnauthorized());
    SecurityContext context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
    context.setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
        "7", null, java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
    session.setAttribute(org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    mvc.perform(post(path).session(session).contentType("application/json").content(body))
        .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    mvc.perform(post(path).session(session).header("X-CSRF-TOKEN", token).contentType("application/json").content("{}"))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(locks);
  }
}
