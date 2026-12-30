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
  private AdminTestSessions() {}

  /** 관리자 정보와 Spring Security의 관리자 권한을 같은 모의 세션에 설정함. */
  static MockHttpSession authenticated(String id, String displayName) {
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession(id, displayName, Instant.now()));
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(id, null,
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    return session;
  }

  /** 전달한 세션으로 CSRF 발급 API를 호출하고 응답 본문에서 토큰을 추출함. */
  static String csrfFor(MockMvc mvc, ObjectMapper json, MockHttpSession session) throws Exception {
    MvcResult result = mvc.perform(get("/api/v1/admin/csrf").session(session)).andExpect(status().isOk()).andReturn();
    return json.readTree(result.getResponse().getContentAsByteArray()).get("token").asString();
  }
}
