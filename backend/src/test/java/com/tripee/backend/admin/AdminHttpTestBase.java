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
    // 이 세션에서 발급받은 토큰으로 이후 쓰기 요청의 CSRF 검사를 통과시킴.
    MvcResult result = mvc.perform(get(ROOT + "/csrf").session(session)).andExpect(status().isOk()).andReturn();
    csrf = new JsonMapper().readTree(result.getResponse().getContentAsByteArray()).get("token").asString();
  }
  /**
   * 테스트마다 발급받은 CSRF 토큰을 해당 세션과 함께 요청에 설정함.
   *
   * @param <B> 호출자가 사용하는 구체적인 MockMvc 요청 빌더 타입
   * @param request 세션과 토큰을 추가할 요청
   * @return 인증된 세션과 CSRF 헤더를 설정한 같은 요청 빌더
   */
  <B extends AbstractMockHttpServletRequestBuilder<B>> B auth(B request) {
    return request.session(session).header("X-CSRF-TOKEN", csrf);
  }
  /**
   * 관리자 인증과 도시 편집권을 모두 요구하는 요청을 구성함.
   *
   * @param <B> 편집 요청에 사용하는 MockMvc 요청 빌더 타입
   * @param request 편집권 검사를 거칠 요청
   * @return 인증 정보와 편집 토큰을 설정한 같은 요청 빌더
   */
  <B extends AbstractMockHttpServletRequestBuilder<B>> B lease(B request) {
    return auth(request).header("X-Edit-Lock-Token", TOKEN);
  }
  /**
   * 보안 및 입력 오류가 서비스 호출 전에 차단됐는지 한 번에 확인할 수 있도록 모의 객체를 모음.
   *
   * @return 호출 여부를 검사할 관리자 서비스 모의 객체 배열
   */
  Object[] services() { return new Object[]{cities, locks, drafts, safety, photos, sources, audit, dictionaries, suggestions}; }

  /**
   * 오류 상태와 코드, 요청 경로, 설명과 추적 ID가 문제 상세 응답 형식에 맞는지 함께 검사함.
   *
   * @param code HTTP 응답과 오류 본문 양쪽에 기대하는 상태 값
   * @param error 문제 상세 응답의 서비스 오류 코드
   * @param path 오류가 발생한 요청의 URI
   * @return 공통 오류 계약 전체를 검사하는 MockMvc 응답 검증기
   */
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
