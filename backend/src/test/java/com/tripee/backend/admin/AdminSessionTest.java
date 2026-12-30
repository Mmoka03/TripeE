package com.tripee.backend.admin;

import org.junit.jupiter.api.Tag;

import com.tripee.backend.controller.admin.*;
import com.tripee.backend.service.admin.*;
import com.tripee.backend.repository.admin.*;
import com.tripee.backend.config.admin.*;


import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 관리자 로그인과 로그아웃, CSRF 토큰 교체와 유휴 만료 시각의 변화를 검증함. */
@WebMvcTest({AdminSessionController.class, CsrfController.class})
@org.springframework.context.annotation.Import(AdminSessionService.class)
@ActiveProfiles("postgres")
@Tag("controller")
class AdminSessionTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @MockitoBean AdminAccounts accounts;
  @MockitoBean Clock clock;
  Instant now = Instant.parse("2026-11-19T00:00:00Z");
  MockHttpSession session;
  String token;

  /** 모의 시각을 고정하고 활성 관리자 계정과 로그인 요청용 CSRF 토큰을 준비함. */
  @BeforeEach
  void prepare() throws Exception {
    when(clock.instant()).thenReturn(now);
    when(accounts.find("admin")).thenReturn(Optional.of(new AdminAccounts.Account(
        "9007199254740993", "A", new BCryptPasswordEncoder().encode("correct-password"), true)));
    csrf();
  }

  /** 기존 세션이 있으면 재사용해 CSRF 토큰을 요청하고 후속 요청에 사용할 세션과 토큰을 보관함. */
  void csrf() throws Exception {
    MockHttpServletRequestBuilder request = get("/api/v1/admin/csrf");
    if (session != null) request.session(session);
    MvcResult result = mvc.perform(request).andExpect(status().isOk()).andReturn();
    session = (MockHttpSession) result.getRequest().getSession(false);
    token = json.readTree(result.getResponse().getContentAsByteArray()).get("token").asString();
  }

  /** 활성 계정으로 로그인해 관리자 식별 정보와 최초 유휴 만료 시각을 확인함. */
  void login() throws Exception {
    mvc.perform(post("/api/v1/admin/session").session(session).header("X-CSRF-TOKEN", token)
        .contentType("application/json").content("""
        {"loginId":"admin","password":"correct-password"}
        """))
        .andExpect(status().isOk()).andExpect(jsonPath("$.admin.id").value("9007199254740993"))
        .andExpect(jsonPath("$.admin.displayName").value("A"))
        .andExpect(jsonPath("$.idleExpiresAt").value("2026-11-19T01:00:00Z"));
  }

  /** 로그인으로 세션 ID가 바뀌고 새 CSRF 토큰을 사용한 로그아웃이 세션을 무효화하는지 확인함. */
  @Test
  void rotatesSessionAndCsrfThenLogoutInvalidatesOnlyThisSession() throws Exception {
    String originalId = session.getId();
    String originalToken = token;
    login();
    assertThat(session.getId()).isNotEqualTo(originalId);
    mvc.perform(delete("/api/v1/admin/session").session(session).header("X-CSRF-TOKEN", originalToken))
        .andExpect(status().isForbidden());
    csrf();
    mvc.perform(delete("/api/v1/admin/session").session(session).header("X-CSRF-TOKEN", token))
        .andExpect(status().isNoContent());
    assertThat(session.isInvalid()).isTrue();
    mvc.perform(get("/api/v1/admin/session")).andExpect(status().isUnauthorized());
  }

  /** 만료 직전 상태 조회가 마지막 활동 시각을 바꾸지 않고 만료 시점의 클릭도 세션을 되살리지 못하는지 확인함. */
  @Test
  void pollingDoesNotExtendActivityAndExpirationCannotBeRevived() throws Exception {
    login();
    csrf();
    when(clock.instant()).thenReturn(now.plusSeconds(3599));
    mvc.perform(get("/api/v1/admin/session").session(session))
        .andExpect(status().isOk()).andExpect(jsonPath("$.lastActivityAt").value(now.toString()));
    when(clock.instant()).thenReturn(now.plusSeconds(3600));
    mvc.perform(post("/api/v1/admin/session/activity").session(session).header("X-CSRF-TOKEN", token)
        .contentType("application/json").content("{\"event\":\"CLICK\"}"))
        .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("SESSION_EXPIRED"));
  }

  /** 로그인 10분 뒤 화면 이동을 알리면 만료 시각도 10분 늦춰지는지 확인함. */
  @Test
  void explicitActivityExtendsExpiry() throws Exception {
    login();
    csrf();
    when(clock.instant()).thenReturn(now.plusSeconds(600));
    mvc.perform(post("/api/v1/admin/session/activity").session(session).header("X-CSRF-TOKEN", token)
        .contentType("application/json").content("{\"event\":\"NAVIGATION\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.idleExpiresAt").value("2026-11-19T01:10:00Z"));
  }

  /** 없는 계정, 비활성 계정, 비밀번호 오류에 같은 인증 실패 코드를 반환하는지 확인함. */
  @Test
  void unknownInactiveAndWrongPasswordAllReturnGenericCredentialsError() throws Exception {
    for (String id : new String[]{"missing", "admin", "inactive"}) {
      when(accounts.find("inactive")).thenReturn(Optional.of(new AdminAccounts.Account("2", "B",
          new BCryptPasswordEncoder().encode("wrong"), false)));
      mvc.perform(post("/api/v1/admin/session").session(session).header("X-CSRF-TOKEN", token)
          .contentType("application/json").content("{\"loginId\":\"" + id + "\",\"password\":\"wrong\"}"))
          .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }
  }

  /** 비밀번호를 누락하거나 임의로 역할을 지정한 로그인 요청을 형식 오류로 거부하는지 확인함. */
  @Test
  void malformedAndUnknownFieldsAreRejected() throws Exception {
    mvc.perform(post("/api/v1/admin/session").session(session).header("X-CSRF-TOKEN", token)
        .contentType("application/json").content("{\"loginId\":\"admin\"}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    mvc.perform(post("/api/v1/admin/session").session(session).header("X-CSRF-TOKEN", token)
        .contentType("application/json").content("{\"loginId\":\"admin\",\"password\":\"x\",\"role\":\"admin\"}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
  }
}
