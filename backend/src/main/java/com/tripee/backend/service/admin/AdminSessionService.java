package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.AdminAccounts;
import com.tripee.backend.common.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.ObjectProvider;

/** 관리자 자격 증명과 HTTP 세션, Spring Security 인증 상태의 생명주기를 관리함. */
@Service
@Profile("postgres")
public class AdminSessionService {
  private final AdminAccounts accounts;
  private final Clock clock;
  private final ObjectProvider<EditLockService> locks;
  private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
  /** 등록되지 않은 ID도 비밀번호 대조를 거치도록 한 번 생성해 두는 대체 해시임. */
  private final String absentAccountHash = passwords.encode("unusable-fallback-password");
  private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();

  /**
   * 로그인 검증과 로그아웃 시 편집권 정리에 필요한 의존성을 연결함.
   *
   * @param accounts 관리자 계정과 비밀번호 해시 조회 저장소
   * @param clock 세션 및 요청 시각을 판정할 서버 시계
   * @param locks 편집권 서비스가 구성된 경우에만 이를 제공하는 공급자
   */
  public AdminSessionService(AdminAccounts accounts, Clock clock, ObjectProvider<EditLockService> locks) {
    this.accounts = accounts;
    this.clock = clock;
    this.locks = locks;
  }

  /**
   * 활성 계정의 비밀번호를 검사한 뒤 세션 ID를 교체하고 인증 정보를 저장하며 기존 CSRF 토큰을 비움.
   *
   * @param loginId 관리자 로그인 ID
   * @param password 비밀번호 검증에만 사용할 입력값
   * @param request 세션 ID를 교체하고 인증 정보를 저장할 HTTP 요청
   * @param response 인증 상태 저장과 기존 CSRF 토큰 제거에 사용할 응답
   * @return 인증 직후 관리자와 세션 만료 정보
   * @throws ApiException 입력이 잘못되거나 활성 계정으로 인증할 수 없는 경우
   */
  public AdminSession.View login(String loginId, String password, HttpServletRequest request, HttpServletResponse response) {
    if (loginId == null || loginId.isBlank() || loginId.length() > 64
        || password == null || password.isBlank() || password.length() > 1024) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "로그인 입력을 확인해 주세요.");
    }
    Optional<AdminAccounts.Account> account = accounts.find(loginId);
    // 계정이 없어도 비밀번호 대조 과정을 거치고 인증 실패 응답은 동일하게 유지함.
    String hash = account.map(AdminAccounts.Account::passwordHash).orElse(absentAccountHash);
    boolean matches;
    try {
      matches = passwords.matches(password, hash);
    } catch (IllegalArgumentException invalidEncoding) {
      matches = false;
    }
    if (!matches || account.isEmpty() || !account.get().active()) {
      throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "로그인 정보를 확인해 주세요.");
    }
    AdminAccounts.Account authenticated = account.orElseThrow();
    request.getSession();
    request.changeSessionId();
    var state = new AdminSession(authenticated.id(), authenticated.displayName(), clock.instant());
    request.getSession().setAttribute(AdminSession.ATTRIBUTE, state);
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
        authenticated.id(), null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    SecurityContextHolder.setContext(context);
    contexts.saveContext(context, request, response);
    new HttpSessionCsrfTokenRepository().saveToken(null, request, response);
    return state.view(clock.instant(), false);
  }

  /**
   * 유휴 만료 시각을 연장하지 않고 현재 로그인 정보를 조회함.
   *
   * @param request 관리자 세션이 연결된 HTTP 요청
   * @return 실제 활동 시각을 변경하지 않은 세션 정보
   * @throws ApiException 세션의 유휴 시간이 지난 경우
   */
  public AdminSession.View current(HttpServletRequest request) {
    return state(request).view(clock.instant(), false);
  }

  /**
   * 입력, 클릭, 화면 이동만 관리자 활동으로 인정해 유휴 만료 시각을 갱신함.
   *
   * @param event 실제 사용자가 수행한 {@code INPUT}, {@code CLICK}, {@code NAVIGATION} 중 하나
   * @param request 관리자 세션이 연결된 HTTP 요청
   * @return 활동을 반영한 마지막 활동 시각과 새 만료 시각을 포함한 세션 정보
   * @throws ApiException 활동 종류가 허용되지 않거나 세션이 만료된 경우
   */
  public AdminSession.View activity(String event, HttpServletRequest request) {
    if (event == null || !List.of("INPUT", "CLICK", "NAVIGATION").contains(event)) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "활동 종류를 확인해 주세요.");
    }
    return state(request).view(clock.instant(), true);
  }

  /**
   * 세션에 연결된 편집권을 반납한 뒤 세션과 인증 정보를 정리함.
   *
   * @param request 연결된 편집권과 인증 상태를 정리할 로그아웃 요청
   */
  public void logout(HttpServletRequest request) {
    EditLockService service = locks.getIfAvailable();
    if (service != null) service.releaseSession(request.getSession(false));
    request.getSession(false).invalidate();
    SecurityContextHolder.clearContext();
  }

  /**
   * 인증 필터를 통과한 요청에서 기존 세션의 관리자 상태를 읽음.
   *
   * @param request 관리자 세션이 연결된 HTTP 요청
   * @return 세션 속성에 저장된 관리자 상태, 속성이 없으면 {@code null}
   */
  private static AdminSession state(HttpServletRequest request) {
    return (AdminSession) request.getSession(false).getAttribute(AdminSession.ATTRIBUTE);
  }

}
