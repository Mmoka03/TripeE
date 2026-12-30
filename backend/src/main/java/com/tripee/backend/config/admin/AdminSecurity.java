package com.tripee.backend.config.admin;

import com.tripee.backend.common.exception.ApiProblems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CsrfException;
import tools.jackson.databind.ObjectMapper;

/** 관리자 경로에 적용할 인증, 세션 만료 검사와 CSRF 오류 처리를 구성함. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableWebSecurity
@Import(AdminClock.class)
public class AdminSecurity {
  /**
   * 로그인과 CSRF 토큰 조회를 익명 사용자에게 허용하고 나머지 관리자 요청에는 인증을 요구함.
   *
   * @param http 관리자 경로에만 보안 규칙을 적용할 설정 객체
   * @param json 공통 오류 응답을 JSON으로 직렬화할 매퍼
   * @param clock 관리자 세션의 만료 여부를 계산할 시계
   * @return 세션 만료, 인증 여부와 CSRF 검사를 처리하는 관리자용 필터 체인
   * @throws Exception 보안 설정 또는 필터 체인 구성에 실패한 경우
   */
  @Bean
  public SecurityFilterChain adminEndpoints(HttpSecurity http, ObjectMapper json, Clock clock) throws Exception {
    // 인증 전 토큰 발급과 로그인 경로를 열어 두되 로그인 POST에도 기본 CSRF 검사를 유지함.
    http.securityMatcher("/api/v1/admin/**")
        .authorizeHttpRequests(auth -> auth
            .requestMatchers(HttpMethod.GET, "/api/v1/admin/csrf").permitAll()
            .requestMatchers(HttpMethod.POST, "/api/v1/admin/session").permitAll()
            .anyRequest().authenticated())
        .requestCache(cache -> cache.disable())
        .exceptionHandling(errors -> errors
            .authenticationEntryPoint((req, res, ex) -> writeError(json, req, res, HttpStatus.UNAUTHORIZED,
                "AUTH_REQUIRED", "관리자 로그인이 필요합니다."))
            .accessDeniedHandler((req, res, ex) -> {
              if (ex instanceof CsrfException) {
                writeError(json, req, res, HttpStatus.FORBIDDEN, "CSRF_INVALID", "CSRF 토큰을 다시 받아 주세요.");
              } else {
                writeError(json, req, res, HttpStatus.FORBIDDEN, "FORBIDDEN", "접근 권한이 없습니다.");
              }
            }));
    // 세션의 인증 정보를 로드한 다음 유휴 만료를 확인해야 만료된 인증까지 함께 제거할 수 있음.
    http.addFilterAfter(new AdminSessionExpiryFilter(clock, json), SecurityContextHolderFilter.class);
    return http.build();
  }

  /**
   * 컨트롤러 진입 전에 발생한 인증·인가 오류도 공통 API 오류 형식으로 기록함.
   *
   * @param json 공통 오류 응답을 JSON으로 직렬화할 매퍼
   * @param req 오류가 발생한 요청 경로를 가져올 HTTP 요청
   * @param res 오류 상태와 {@code application/problem+json} 본문을 직접 쓸 응답
   * @param status 클라이언트에 보낼 HTTP 응답 상태
   * @param code 클라이언트가 오류 원인에 따라 처리 방식을 선택할 서비스 코드
   * @param detail 입력 원문이나 내부 예외를 노출하지 않는 오류 안내 문구
   * @throws IOException 오류 본문을 응답 스트림에 쓸 수 없는 경우
   */
  public static void writeError(ObjectMapper json, HttpServletRequest req, HttpServletResponse res,
                                 HttpStatus status, String code, String detail) throws IOException {
    res.setStatus(status.value());
    res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    json.writeValue(res.getOutputStream(), ApiProblems.problem(status, code, detail, req));
  }
}
