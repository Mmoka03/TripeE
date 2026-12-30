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
  /**
   * 매개변수화한 보안 테스트에서 HTTP 메서드와 경로를 묶고 테스트 이름에도 두 값을 함께 표시함.
   *
   * @param method 요청에 사용할 HTTP 메서드
   * @param path 테스트할 관리자 API 경로
   */
  record Route(String method,String path) {
    /**
     * 매개변수화된 테스트가 실패했을 때 요청을 구분할 수 있게 표시함.
     *
     * @return HTTP 메서드와 경로를 공백으로 연결한 문자열
     */
    @Override public String toString(){return method+" "+path;}
  }
  /**
   * 인증 검사와 요청 바인딩 테스트에서 공통으로 순회할 HTTP 메서드와 경로를 정의함.
   *
   * @return 인증과 입력 바인딩을 검사할 관리자 요청 조합
   */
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
  /**
   * 조회를 제외해 CSRF 검증이 필요한 요청만 추림.
   *
   * @return 공통 테스트 경로 중 GET을 제외한 쓰기 요청
   */
  static Stream<Route> writes(){return routes().filter(r->!r.method().equals("GET"));}
  /**
   * CSRF 토큰이 유효해도 관리자 인증 정보가 없으면 각 경로에서 로그인을 요구하는지 확인함.
   *
   * @param r 인증 정보를 지우고 유효한 CSRF 토큰만 보낼 요청
   */
  @ParameterizedTest @MethodSource("routes") void validCsrfDoesNotGrantAnonymousAccess(Route r) throws Exception {
    session.removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);session.removeAttribute(AdminSession.ATTRIBUTE);
    mvc.perform(auth(request(HttpMethod.valueOf(r.method()),r.path())).contentType("application/json").content("{}")).andExpect(problem(401,"AUTH_REQUIRED",r.path()));verifyNoInteractions(services());
  }
  /**
   * 유휴 만료 시점에 도달한 세션으로 요청하면 서비스 호출 전에 세션 만료 오류를 반환하는지 확인함.
   *
   * @param r 유휴 만료 시점의 세션으로 호출할 요청
   */
  @ParameterizedTest @MethodSource("routes") void expiredSessionCannotReachAnyService(Route r) throws Exception {
    when(clock.instant()).thenReturn(AdminMockFixtures.NOW.plusSeconds(3600));
    mvc.perform(auth(request(HttpMethod.valueOf(r.method()),r.path())).contentType("application/json").content("{}")).andExpect(problem(401,"SESSION_EXPIRED",r.path()));verifyNoInteractions(services());
  }
  /**
   * 로그인한 관리자의 쓰기 요청에도 CSRF 헤더가 없으면 403으로 차단되는지 확인함.
   *
   * @param r CSRF 토큰을 생략할 쓰기 요청
   */
  @ParameterizedTest @MethodSource("writes") void missingCsrfStopsEveryWriteBeforeBinding(Route r) throws Exception {
    mvc.perform(request(HttpMethod.valueOf(r.method()),r.path()).session(session).contentType("application/json").content("{}")).andExpect(problem(403,"CSRF_INVALID",r.path()));verifyNoInteractions(services());
  }
  /**
   * 잘못된 CSRF 토큰을 제출하면 쓰기 작업이 실행되지 않고 CSRF 검증 오류를 받는지 확인함.
   *
   * @param r 유효하지 않은 CSRF 토큰을 보낼 쓰기 요청
   */
  @ParameterizedTest @MethodSource("writes") void invalidCsrfStopsEveryWriteBeforeBinding(Route r) throws Exception {
    mvc.perform(request(HttpMethod.valueOf(r.method()),r.path()).session(session).header("X-CSRF-TOKEN","invalid").contentType("application/json").content("{}")).andExpect(problem(403,"CSRF_INVALID",r.path()));verifyNoInteractions(services());
  }
}
