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

  /**
   * 만료 시각 판정과 인증 오류 형식을 나머지 관리자 API와 공유함.
   *
   * @param clock 관리자 세션의 만료 여부를 계산할 시계
   * @param json 공통 오류 응답을 JSON으로 직렬화할 매퍼
   */
  public AdminSessionExpiryFilter(Clock clock, ObjectMapper json) {
    this.clock = clock;
    this.json = json;
  }

  /**
   * 만료된 관리자 세션을 발견하면 세션과 인증 정보를 정리하고 401로 요청을 종료함.
   *
   * @param request 새 세션을 만들지 않고 기존 로그인 정보를 확인할 요청
   * @param response 세션 만료 시 401 오류가 기록되는 응답
   * @param chain 세션 만료로 중단되지 않은 요청만 전달할 다음 필터
   * @throws ServletException 후속 필터나 서블릿의 요청 처리가 실패한 경우
   * @throws IOException 요청 또는 응답을 처리하는 중 입출력 오류가 발생한 경우
   */
  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    // 인증 전 토큰 요청에도 실행되므로 만료 여부를 보려고 세션을 새로 만들지 않음.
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
