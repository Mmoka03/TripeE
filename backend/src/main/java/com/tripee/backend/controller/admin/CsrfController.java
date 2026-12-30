package com.tripee.backend.controller.admin;

import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 요청의 CSRF 검증에 사용할 토큰을 발급받는 경로를 제공함. */
@RestController
public class CsrfController {
  /**
   * 로그인 요청을 포함한 관리자 변경 요청에 사용할 CSRF 헤더 이름과 토큰을 발급함.
   * 로그인 전에도 호출할 수 있으며 로그인·로그아웃 후에는 새 토큰을 받아야 함.
   *
   * @param csrf 현재 요청에 대해 Spring Security가 제공한 CSRF 토큰
   * @return 다음 관리자 변경 요청에 사용할 헤더 이름과 토큰 값
   * @see "docs/backend/openapi-v1.json · getCsrf"
   */
  @GetMapping("/api/v1/admin/csrf")
  public TokenResponse csrf(CsrfToken csrf) {
    return new TokenResponse(csrf.getHeaderName(), csrf.getToken());
  }

  /**
   * 클라이언트가 헤더 이름을 임의로 정하지 않도록 이름과 값을 묶어 전달함.
   *
   * @param headerName 변경 요청에 추가할 HTTP 헤더 이름
   * @param token 해당 헤더에 그대로 보낼 현재 세션의 CSRF 토큰
   */
  public record TokenResponse(String headerName, String token) {}
}
