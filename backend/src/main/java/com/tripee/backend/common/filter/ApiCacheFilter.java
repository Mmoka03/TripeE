package com.tripee.backend.common.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** API 응답에 적용할 기본 캐시 정책을 설정함. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class ApiCacheFilter extends OncePerRequestFilter {
  /**
   * API 경로에만 저장 금지 헤더를 설정하고 다음 필터로 요청을 넘김.
   *
   * @param request API 경로와 컨텍스트 경로를 확인할 요청
   * @param response 기본 캐시 정책을 적용할 응답
   * @param chain 캐시 헤더 설정 후 요청을 처리할 나머지 필터
   * @throws ServletException 후속 필터나 서블릿의 요청 처리가 실패한 경우
   * @throws IOException 요청 또는 응답을 처리하는 중 입출력 오류가 발생한 경우
   */
  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    // 정적 리소스에 영향을 주지 않도록 API에만 적용하며 사진 응답은 조회 권한별 캐시 정책을 따로 지정함.
    if (request.getRequestURI().startsWith(request.getContextPath() + "/api/v1/")) {
      response.setHeader("Cache-Control", "no-store");
    }
    chain.doFilter(request, response);
  }
}
