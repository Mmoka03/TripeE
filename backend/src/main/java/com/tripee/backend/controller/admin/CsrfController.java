package com.tripee.backend.controller.admin;

import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 관리자 요청의 CSRF 검증에 사용할 토큰을 발급받는 경로를 제공함. */
@RestController
public class CsrfController {
  /** 클라이언트가 다음 요청에 보낼 헤더 이름과 토큰 값을 함께 반환함. */
  @GetMapping("/api/v1/admin/csrf")
  public TokenResponse csrf(CsrfToken csrf) {
    return new TokenResponse(csrf.getHeaderName(), csrf.getToken());
  }

  public record TokenResponse(String headerName, String token) {}
}
