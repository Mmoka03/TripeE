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

final class AdminTestSessions {
  private AdminTestSessions() {}

  static MockHttpSession authenticated(String id, String displayName) {
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession(id, displayName, Instant.now()));
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(id, null,
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    return session;
  }

  static String csrfFor(MockMvc mvc, ObjectMapper json, MockHttpSession session) throws Exception {
    MvcResult result = mvc.perform(get("/api/v1/admin/csrf").session(session)).andExpect(status().isOk()).andReturn();
    return json.readTree(result.getResponse().getContentAsByteArray()).get("token").asString();
  }
}
