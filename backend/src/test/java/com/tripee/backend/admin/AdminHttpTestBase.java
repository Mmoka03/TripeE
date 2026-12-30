package com.tripee.backend.admin;

import com.tripee.backend.controller.admin.*;
import com.tripee.backend.service.admin.*;
import com.tripee.backend.config.admin.AdminSecurity;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.*;

/** 실제 관리자 보안 설정과 모의 서비스로 컨트롤러 테스트에 필요한 세션과 공통 응답 검사를 제공함. */
@WebMvcTest({AdminCityController.class, EditLockController.class, DraftController.class,
    SafetyController.class, PhotoController.class, SourceController.class, AuditController.class,
    AdminDictionaryController.class, ExperienceSuggestionController.class, CsrfController.class})
@Import(AdminSecurity.class)
@ActiveProfiles("postgres")
@Tag("controller")
abstract class AdminHttpTestBase {
  @Autowired MockMvc mvc;
  @MockitoBean AdminCityService cities;
  @MockitoBean EditLockService locks;
  @MockitoBean DraftService drafts;
  @MockitoBean SafetyService safety;
  @MockitoBean PhotoService photos;
  @MockitoBean SourceService sources;
  @MockitoBean AuditService audit;
  @MockitoBean AdminDictionaryService dictionaries;
  @MockitoBean ExperienceSuggestionService suggestions;
  @MockitoBean Clock clock;
  MockHttpSession session;
  String csrf;
  static final String ROOT = "/api/v1/admin";
  static final String CITY_PATH = ROOT + "/cities/" + AdminMockFixtures.CITY;
  static final String TOKEN = "test-only-lease";

  /** 테스트마다 시간을 고정하고 관리자 인증 정보를 세션에 넣은 뒤 같은 세션에서 CSRF 토큰을 발급받아 저장함. */
  @BeforeEach
  void authenticatedSessionAndRealCsrf() throws Exception {
    when(clock.instant()).thenReturn(AdminMockFixtures.NOW);
    session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("3", "테스트 관리자", AdminMockFixtures.NOW));
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("3", null,
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    MvcResult result = mvc.perform(get(ROOT + "/csrf").session(session)).andExpect(status().isOk()).andReturn();
    csrf = new JsonMapper().readTree(result.getResponse().getContentAsByteArray()).get("token").asString();
  }
  <B extends AbstractMockHttpServletRequestBuilder<B>> B auth(B request) {
    return request.session(session).header("X-CSRF-TOKEN", csrf);
  }
  <B extends AbstractMockHttpServletRequestBuilder<B>> B lease(B request) {
    return auth(request).header("X-Edit-Lock-Token", TOKEN);
  }
  Object[] services() { return new Object[]{cities, locks, drafts, safety, photos, sources, audit, dictionaries, suggestions}; }

  /** 오류 상태와 코드, 요청 경로, 설명과 추적 ID가 문제 상세 응답 형식에 맞는지 함께 검사함. */
  static ResultMatcher problem(int code, String error, String path) {
    return result -> {
      status().is(code).match(result);
      content().contentTypeCompatibleWith("application/problem+json").match(result);
      jsonPath("$.status").value(code).match(result);
      jsonPath("$.code").value(error).match(result);
      jsonPath("$.type").value("about:blank").match(result);
      jsonPath("$.title", not(emptyOrNullString())).match(result);
      jsonPath("$.detail", not(emptyOrNullString())).match(result);
      jsonPath("$.instance").value(path).match(result);
      jsonPath("$.traceId", matchesPattern("[0-9a-f-]{36}")).match(result);
    };
  }
}
