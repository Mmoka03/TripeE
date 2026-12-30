package com.tripee.backend.config.admin;

import com.tripee.backend.service.admin.AdminSession;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/** 관리자 요청이 컨트롤러에 도달하기 전에 기존 로그인 세션의 만료 여부를 확인함. */
public final class AdminSessionExpiryFilter extends OncePerRequestFilter {
  private final Clock clock;
  private final ObjectMapper json;

  public AdminSessionExpiryFilter(Clock clock, ObjectMapper json) {
    this.clock = clock;
    this.json = json;
  }

  /** 만료된 관리자 세션을 발견하면 세션과 인증 정보를 정리하고 401로 요청을 종료함. */
  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    HttpSession session = request.getSession(false);
    if (session != null && session.getAttribute(AdminSession.ATTRIBUTE) instanceof AdminSession state
        && state.expired(clock.instant())) {
      session.invalidate();
      SecurityContextHolder.clearContext();
      AdminSecurity.writeError(json, request, response, HttpStatus.UNAUTHORIZED,
          "SESSION_EXPIRED", "세션이 만료되었습니다.");
      return;
    }
    chain.doFilter(request, response);
  }
}
