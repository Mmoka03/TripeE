package com.tripee.backend.admin;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
class AdminHttpBindingTest extends AdminHttpTestBase {
  static Stream<AdminHttpSecurityTest.Route> jsonWrites(){return AdminHttpSecurityTest.writes().filter(r->!(r.path().endsWith("photo-assets") || r.method().equals("DELETE") || r.path().endsWith("heartbeats") || r.method().equals("POST") && r.path().endsWith("/draft")));}
  static Stream<AdminHttpSecurityTest.Route> tokenRoutes(){return AdminHttpSecurityTest.routes().filter(r->(r.path().equals(CITY_PATH) && (r.method().equals("PATCH") || r.method().equals("DELETE"))) || r.path().contains("/draft") || r.path().endsWith("photo-assets") && r.method().equals("GET") || r.path().endsWith("edit-lock") && r.method().equals("DELETE") || r.path().endsWith("heartbeats") || r.method().equals("POST") && r.path().endsWith("/draft"));}
  @ParameterizedTest @MethodSource("jsonWrites")
  void malformedJsonIsRejectedBeforeService(AdminHttpSecurityTest.Route route) throws Exception {
    mvc.perform(lease(request(HttpMethod.valueOf(route.method()),route.path())).contentType("application/json").content("{"))
        .andExpect(problem(400,"MALFORMED_REQUEST",route.path()));verifyNoInteractions(services());
  }
  @ParameterizedTest @MethodSource("tokenRoutes")
  void missingLeaseHeaderIsRejectedBeforeService(AdminHttpSecurityTest.Route route) throws Exception {
    mvc.perform(auth(request(HttpMethod.valueOf(route.method()),route.path())).contentType("application/json").content("{}"))
        .andExpect(problem(400,"MALFORMED_REQUEST",route.path()));verifyNoInteractions(services());
  }
  @ParameterizedTest @ValueSource(strings={"0","-1","abc","9223372036854775808"})
  void numericIdParsingRejectsInvalidIdsWithoutCallingServices(String id) throws Exception {
    String path=ROOT+"/cities/"+id+"/edit-lock";
    mvc.perform(auth(get(path))).andExpect(problem(400,"MALFORMED_REQUEST",path));verifyNoInteractions(services());
  }
  @ParameterizedTest @ValueSource(strings={"/cities","/source-documents","/audit-events"})
  void invalidLimitTypeFailsBindingBeforeServices(String suffix) throws Exception {
    mvc.perform(auth(get(ROOT+suffix).param("limit","not-a-number"))).andExpect(problem(400,"INVALID_QUERY",ROOT+suffix));verifyNoInteractions(services());
  }
}
