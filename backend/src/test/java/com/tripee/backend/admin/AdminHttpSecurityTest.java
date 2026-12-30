package com.tripee.backend.admin;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import com.tripee.backend.service.admin.AdminSession;
import org.springframework.http.HttpMethod;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
/** 관리자 API 경로별로 인증, 세션 만료와 CSRF 검사가 서비스 실행을 차단하는지 검증함. */
class AdminHttpSecurityTest extends AdminHttpTestBase {
  record Route(String method,String path) { @Override public String toString(){return method+" "+path;} }
  /** 인증 검사와 요청 바인딩 테스트에서 공통으로 순회할 HTTP 메서드와 경로를 정의함. */
  static Stream<Route> routes() {
    return Stream.of(
      new Route("GET",ROOT+"/cities"),new Route("POST",ROOT+"/cities"),new Route("GET",CITY_PATH),new Route("PATCH",CITY_PATH),new Route("DELETE",CITY_PATH),
      new Route("GET",CITY_PATH+"/edit-lock"),new Route("POST",CITY_PATH+"/edit-lock"),new Route("DELETE",CITY_PATH+"/edit-lock"),new Route("POST",CITY_PATH+"/edit-lock/heartbeats"),
      new Route("GET",CITY_PATH+"/draft"),new Route("POST",CITY_PATH+"/draft"),new Route("PUT",CITY_PATH+"/draft"),new Route("DELETE",CITY_PATH+"/draft"),
      new Route("POST",CITY_PATH+"/draft/preview"),new Route("POST",CITY_PATH+"/draft/publications"),new Route("POST",CITY_PATH+"/draft/safety-reviews"),
      new Route("GET",CITY_PATH+"/safety"),new Route("PUT",CITY_PATH+"/safety"),new Route("GET",CITY_PATH+"/photo-assets"),new Route("POST",CITY_PATH+"/photo-assets"),
      new Route("GET",ROOT+"/source-documents"),new Route("POST",ROOT+"/source-documents"),new Route("GET",ROOT+"/source-documents/7"),
      new Route("GET",ROOT+"/countries"),new Route("GET",ROOT+"/tags"),new Route("GET",ROOT+"/audit-events"),new Route("GET",ROOT+"/audit-events/41"),
      new Route("GET",CITY_PATH+"/revisions/101"),new Route("POST",CITY_PATH+"/draft/experience-suggestions"));
  }
  static Stream<Route> writes(){return routes().filter(r->!r.method().equals("GET"));}
  /** CSRF 토큰이 유효해도 관리자 인증 정보가 없으면 각 경로에서 로그인을 요구하는지 확인함. */
  @ParameterizedTest @MethodSource("routes") void validCsrfDoesNotGrantAnonymousAccess(Route r) throws Exception {
    session.removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);session.removeAttribute(AdminSession.ATTRIBUTE);
    mvc.perform(auth(request(HttpMethod.valueOf(r.method()),r.path())).contentType("application/json").content("{}")).andExpect(problem(401,"AUTH_REQUIRED",r.path()));verifyNoInteractions(services());
  }
  /** 유휴 만료 시점에 도달한 세션으로 요청하면 서비스 호출 전에 세션 만료 오류를 반환하는지 확인함. */
  @ParameterizedTest @MethodSource("routes") void expiredSessionCannotReachAnyService(Route r) throws Exception {
    when(clock.instant()).thenReturn(AdminMockFixtures.NOW.plusSeconds(3600));
    mvc.perform(auth(request(HttpMethod.valueOf(r.method()),r.path())).contentType("application/json").content("{}")).andExpect(problem(401,"SESSION_EXPIRED",r.path()));verifyNoInteractions(services());
  }
  /** 로그인한 관리자의 쓰기 요청에도 CSRF 헤더가 없으면 403으로 차단되는지 확인함. */
  @ParameterizedTest @MethodSource("writes") void missingCsrfStopsEveryWriteBeforeBinding(Route r) throws Exception {
    mvc.perform(request(HttpMethod.valueOf(r.method()),r.path()).session(session).contentType("application/json").content("{}")).andExpect(problem(403,"CSRF_INVALID",r.path()));verifyNoInteractions(services());
  }
  /** 잘못된 CSRF 토큰을 제출하면 쓰기 작업이 실행되지 않고 CSRF 검증 오류를 받는지 확인함. */
  @ParameterizedTest @MethodSource("writes") void invalidCsrfStopsEveryWriteBeforeBinding(Route r) throws Exception {
    mvc.perform(request(HttpMethod.valueOf(r.method()),r.path()).session(session).header("X-CSRF-TOKEN","invalid").contentType("application/json").content("{}")).andExpect(problem(403,"CSRF_INVALID",r.path()));verifyNoInteractions(services());
  }
}
