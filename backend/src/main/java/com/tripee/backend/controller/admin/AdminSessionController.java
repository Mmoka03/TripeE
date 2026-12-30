package com.tripee.backend.controller.admin;

import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.AdminSessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** 관리자 로그인, 세션 조회, 활동 갱신과 로그아웃 요청을 처리함. */
@RestController
@Profile("postgres")
public class AdminSessionController {
  private final AdminSessionService sessions;

  public AdminSessionController(AdminSessionService sessions) {
    this.sessions = sessions;
  }

  /** 로그인 후 세션 ID를 교체하고 관리자 정보와 만료 시각을 반환함. */
  @PostMapping("/api/v1/admin/session")
  public AdminSession.View login(@RequestBody Login input, HttpServletRequest request, HttpServletResponse response) {
    return sessions.login(input.loginId(), input.password(), request, response);
  }

  /** 로그인 활동을 갱신하지 않고 현재 세션 상태를 조회함. */
  @GetMapping("/api/v1/admin/session")
  public AdminSession.View current(HttpServletRequest request) {
    return sessions.current(request);
  }

  /** 세션 연장 대상인 활동을 확인하고 갱신된 세션 정보를 반환함. */
  @PostMapping("/api/v1/admin/session/activity")
  public AdminSession.View activity(@RequestBody Activity input, HttpServletRequest request) {
    return sessions.activity(input.event(), request);
  }

  /** 관리자 세션을 종료하고 본문 없이 응답함. */
  @DeleteMapping("/api/v1/admin/session")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void logout(HttpServletRequest request) {
    sessions.logout(request);
  }

  public record Login(String loginId, String password) {}
  public record Activity(String event) {}
}
