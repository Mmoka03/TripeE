package com.tripee.backend.admin;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import com.tripee.backend.service.admin.AdminSession;
import org.springframework.http.HttpMethod;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
class AdminHttpSecurityTest extends AdminHttpTestBase {
  record Route(String method,String path) { @Override public String toString(){return method+" "+path;} }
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
  @ParameterizedTest @MethodSource("routes") void validCsrfDoesNotGrantAnonymousAccess(Route r) throws Exception {
    session.removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);session.removeAttribute(AdminSession.ATTRIBUTE);
    mvc.perform(auth(request(HttpMethod.valueOf(r.method()),r.path())).contentType("application/json").content("{}")).andExpect(problem(401,"AUTH_REQUIRED",r.path()));verifyNoInteractions(services());
  }
  @ParameterizedTest @MethodSource("routes") void expiredSessionCannotReachAnyService(Route r) throws Exception {
    when(clock.instant()).thenReturn(AdminMockFixtures.NOW.plusSeconds(3600));
    mvc.perform(auth(request(HttpMethod.valueOf(r.method()),r.path())).contentType("application/json").content("{}")).andExpect(problem(401,"SESSION_EXPIRED",r.path()));verifyNoInteractions(services());
  }
  @ParameterizedTest @MethodSource("writes") void missingCsrfStopsEveryWriteBeforeBinding(Route r) throws Exception {
    mvc.perform(request(HttpMethod.valueOf(r.method()),r.path()).session(session).contentType("application/json").content("{}")).andExpect(problem(403,"CSRF_INVALID",r.path()));verifyNoInteractions(services());
  }
  @ParameterizedTest @MethodSource("writes") void invalidCsrfStopsEveryWriteBeforeBinding(Route r) throws Exception {
    mvc.perform(request(HttpMethod.valueOf(r.method()),r.path()).session(session).header("X-CSRF-TOKEN","invalid").contentType("application/json").content("{}")).andExpect(problem(403,"CSRF_INVALID",r.path()));verifyNoInteractions(services());
  }
}
