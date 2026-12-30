package com.tripee.backend.admin;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
/** 관리자 요청의 본문, 헤더, 경로 변수와 쿼리 변환 오류가 서비스 호출 전에 처리되는지 검증함. */
class AdminHttpBindingTest extends AdminHttpTestBase {
  /**
   * 사진 업로드와 본문 없는 작업을 제외해 JSON 구문 오류를 시험할 쓰기 요청을 선별함.
   *
   * @return 잘못된 JSON 본문을 보낼 관리자 요청 목록
   */
  static Stream<AdminHttpSecurityTest.Route> jsonWrites(){return AdminHttpSecurityTest.writes().filter(r->!(r.path().endsWith("photo-assets") || r.method().equals("DELETE") || r.path().endsWith("heartbeats") || r.method().equals("POST") && r.path().endsWith("/draft")));}
  /**
   * 편집 잠금 토큰이 필요한 도시 변경, 초안 처리, 사진 조회와 잠금 관리 경로를 선별함.
   *
   * @return 편집권 토큰 누락 검증에 사용할 HTTP 메서드와 경로
   */
  static Stream<AdminHttpSecurityTest.Route> tokenRoutes(){return AdminHttpSecurityTest.routes().filter(r->(r.path().equals(CITY_PATH) && (r.method().equals("PATCH") || r.method().equals("DELETE"))) || r.path().contains("/draft") || r.path().endsWith("photo-assets") && r.method().equals("GET") || r.path().endsWith("edit-lock") && r.method().equals("DELETE") || r.path().endsWith("heartbeats") || r.method().equals("POST") && r.path().endsWith("/draft"));}
  /**
   * 닫히지 않은 JSON 본문을 보낸 각 쓰기 요청이 서비스 호출 없이 400으로 거부되는지 확인함.
   *
   * @param route 닫히지 않은 JSON 객체를 전송할 쓰기 경로
   */
  @ParameterizedTest @MethodSource("jsonWrites")
  void malformedJsonIsRejectedBeforeService(AdminHttpSecurityTest.Route route) throws Exception {
    mvc.perform(lease(request(HttpMethod.valueOf(route.method()),route.path())).contentType("application/json").content("{"))
        .andExpect(problem(400,"MALFORMED_REQUEST",route.path()));verifyNoInteractions(services());
  }
  /**
   * 편집 잠금 헤더가 필수인 경로에서는 인증된 요청도 토큰이 없으면 400으로 거부되는지 확인함.
   *
   * @param route 편집권 토큰 없이 호출할 관리자 경로
   */
  @ParameterizedTest @MethodSource("tokenRoutes")
  void missingLeaseHeaderIsRejectedBeforeService(AdminHttpSecurityTest.Route route) throws Exception {
    mvc.perform(auth(request(HttpMethod.valueOf(route.method()),route.path())).contentType("application/json").content("{}"))
        .andExpect(problem(400,"MALFORMED_REQUEST",route.path()));verifyNoInteractions(services());
  }
  /**
   * 잠금 조회 경로의 도시 ID가 양수가 아니거나 long 범위를 넘으면 서비스를 호출하지 않는지 확인함.
   *
   * @param id 편집권 조회 경로에 넣을 잘못된 도시 ID
   */
  @ParameterizedTest @ValueSource(strings={"0","-1","abc","9223372036854775808"})
  void numericIdParsingRejectsInvalidIdsWithoutCallingServices(String id) throws Exception {
    String path=ROOT+"/cities/"+id+"/edit-lock";
    mvc.perform(auth(get(path))).andExpect(problem(400,"MALFORMED_REQUEST",path));verifyNoInteractions(services());
  }
  /**
   * 도시, 출처, 감사 이력 목록의 조회 건수가 숫자가 아니면 쿼리 오류로 응답하는지 확인함.
   *
   * @param suffix 관리자 API 기본 경로 뒤에 붙일 목록 경로
   */
  @ParameterizedTest @ValueSource(strings={"/cities","/source-documents","/audit-events"})
  void invalidLimitTypeFailsBindingBeforeServices(String suffix) throws Exception {
    mvc.perform(auth(get(ROOT+suffix).param("limit","not-a-number"))).andExpect(problem(400,"INVALID_QUERY",ROOT+suffix));verifyNoInteractions(services());
  }
}
