package com.tripee.backend.admin;

import org.junit.jupiter.api.Tag;

import com.tripee.backend.controller.admin.*;
import com.tripee.backend.service.admin.*;
import com.tripee.backend.repository.admin.*;
import com.tripee.backend.config.admin.*;


import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 실제 보안 필터를 거쳐 로그인 전 CSRF 발급과 익명 사용자의 초안 접근 제한을 검증함. */
@SpringBootTest
@AutoConfigureMockMvc
@Tag("controller")
class AdminBoundaryTest {
  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;

  /** 로그인 전에도 CSRF 헤더 이름과 토큰을 발급하고 응답 캐시를 금지하는지 확인함. */
  @Test
  void issuesSessionCsrfBeforeLogin() throws Exception {
    mvc.perform(get("/api/v1/admin/csrf"))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.headerName").value("X-CSRF-TOKEN"))
        .andExpect(jsonPath("$.token").isNotEmpty());
  }

  /** 익명 사용자가 초안을 조회하면 요청 경로와 추적 ID가 담긴 401 오류를 받는지 확인함. */
  @Test
  void anonymousDraftReadGetsJsonInsteadOfLoginRedirect() throws Exception {
    mvc.perform(get("/api/v1/admin/cities/1/draft"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("about:blank"))
        .andExpect(jsonPath("$.instance").value("/api/v1/admin/cities/1/draft"))
        .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
        .andExpect(jsonPath("$.traceId").isNotEmpty());
  }

  /** CSRF 토큰 없이 초안을 저장하면 인증 전에도 403 오류로 차단되는지 확인함. */
  @Test
  void draftWriteWithoutCsrfIsRejected() throws Exception {
    mvc.perform(put("/api/v1/admin/cities/1/draft").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
  }

  /** 발급 세션에서는 토큰이 유효해도 로그인이 필요하고, 세션 없이 재사용하면 CSRF 검증에 실패하는지 확인함. */
  @Test
  void issuedTokenWorksOnlyWithItsOriginalSessionAndDoesNotGrantAdminAccess() throws Exception {
    MvcResult issued = mvc.perform(get("/api/v1/admin/csrf")).andReturn();
    MockHttpSession session = (MockHttpSession) issued.getRequest().getSession(false);
    String token = json.readTree(issued.getResponse().getContentAsByteArray()).get("token").asString();

    mvc.perform(put("/api/v1/admin/cities/1/draft").session(session).header("X-CSRF-TOKEN", token))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    mvc.perform(put("/api/v1/admin/cities/1/draft").header("X-CSRF-TOKEN", token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
  }
}
