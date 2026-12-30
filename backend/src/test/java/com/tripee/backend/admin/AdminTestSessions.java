package com.tripee.backend.admin;

import com.tripee.backend.service.admin.AdminSession;
import java.time.Instant;
import java.util.List;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 관리자 통합 테스트에서 로그인 상태를 재현하고 세션에 연결된 CSRF 토큰을 발급받도록 지원함. */
final class AdminTestSessions {
  /** 관리자 테스트용 인증과 토큰 발급을 정적 메서드로 제공함. */
  private AdminTestSessions() {}

  /**
   * 관리자 정보와 Spring Security의 관리자 권한을 같은 모의 세션에 설정함.
   *
   * @param id 인증 주체와 관리자 세션에 동일하게 설정할 ID
   * @param displayName 작업자를 구분할 관리자 표시 이름
   * @return 관리자 권한과 활동 시각을 설정한 새 모의 세션
   */
  static MockHttpSession authenticated(String id, String displayName) {
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession(id, displayName, Instant.now()));
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(id, null,
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    return session;
  }

  /**
   * 전달한 세션으로 CSRF 발급 API를 호출하고 응답 본문에서 토큰을 추출함.
   *
   * @param mvc 토큰 발급 경로를 호출할 테스트 클라이언트
   * @param json 토큰 응답 본문을 읽을 JSON 매퍼
   * @param session 이후 변경 요청에 재사용할 관리자 세션
   * @return 지정한 세션으로 발급받은 CSRF 토큰 값
   */
  static String csrfFor(MockMvc mvc, ObjectMapper json, MockHttpSession session) throws Exception {
    MvcResult result = mvc.perform(get("/api/v1/admin/csrf").session(session)).andExpect(status().isOk()).andReturn();
    return json.readTree(result.getResponse().getContentAsByteArray()).get("token").asString();
  }
}
