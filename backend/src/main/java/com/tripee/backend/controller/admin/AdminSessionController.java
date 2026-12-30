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

  /**
   * 로그인부터 활동 보고와 로그아웃까지 같은 세션 정책을 적용하도록 구성함.
   *
   * @param sessions 인증 및 로그인 세션의 유효 시간을 관리하는 서비스
   */
  public AdminSessionController(AdminSessionService sessions) {
    this.sessions = sessions;
  }

  /**
   * 관리자 기능을 사용하기 위해 계정 정보로 로그인함. 로그인 요청에도 미리 발급받은 CSRF 토큰이 필요함.
   * 인증에 성공하면 세션 ID를 교체하므로 이후 변경 요청에 사용할 CSRF 토큰을 다시 받아야 함.
   *
   * @param input 관리자 로그인 ID와 비밀번호
   * @param request 로그인 성공 시 세션 ID를 교체할 요청
   * @param response 인증 상태를 저장하고 기존 CSRF 토큰을 비울 응답
   * @return 로그인한 관리자, 마지막 활동 시각, 유휴 만료 시각 및 서버 시각
   * @see "docs/backend/openapi-v1.json · loginAdmin"
   */
  @PostMapping("/api/v1/admin/session")
  public AdminSession.View login(@RequestBody Login input, HttpServletRequest request, HttpServletResponse response) {
    return sessions.login(input.loginId(), input.password(), request, response);
  }

  /**
   * 화면을 다시 열었을 때 로그인 유지 여부와 남은 유휴 시간을 확인함.
   * 상태를 주기적으로 조회하는 것만으로 로그인 시간이 연장되지 않도록 마지막 활동 시각을 유지함.
   *
   * @param request 현재 로그인 세션을 식별할 요청
   * @return 최근 활동을 갱신하지 않고 조회한 관리자와 세션의 시간 정보
   * @see "docs/backend/openapi-v1.json · getAdminSession"
   */
  @GetMapping("/api/v1/admin/session")
  public AdminSession.View current(HttpServletRequest request) {
    return sessions.current(request);
  }

  /**
   * 관리자가 직접 입력, 클릭 또는 화면 이동을 했을 때 유휴 만료 시각을 갱신함.
   * 자동 저장이나 편집권 갱신을 사용자 활동으로 보고하지 않으며 만료된 세션은 연장할 수 없음.
   *
   * @param input 유휴 시간을 갱신할 실제 사용자 활동 종류
   * @param request 활동을 기록할 로그인 세션이 연결된 요청
   * @return 활동 반영 후 마지막 활동 시각과 만료 시각이 포함된 세션 정보
   * @see "docs/backend/openapi-v1.json · recordAdminActivity"
   */
  @PostMapping("/api/v1/admin/session/activity")
  public AdminSession.View activity(@RequestBody Activity input, HttpServletRequest request) {
    return sessions.activity(input.event(), request);
  }

  /**
   * 현재 로그인을 종료하면서 이 세션이 보유한 도시 편집권을 반납해 다른 관리자가 편집할 수 있게 함.
   * 같은 계정의 다른 로그인 세션이 보유한 편집권은 유지함.
   * 성공하면 본문 없이 HTTP 204를 반환함.
   *
   * @param request 편집권을 반납하고 무효화할 세션이 연결된 요청
   * @see "docs/backend/openapi-v1.json · logoutAdmin"
   */
  @DeleteMapping("/api/v1/admin/session")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void logout(HttpServletRequest request) {
    sessions.logout(request);
  }

  /**
   * 인증 전에 전달하는 자격 증명임.
   *
   * @param loginId 관리자가 입력한 계정 ID
   * @param password 비밀번호 대조에만 사용할 입력값. 응답이나 이력에 포함하지 않음
   */
  public record Login(String loginId, String password) {}
  /**
   * 서버가 요청을 수신한 시각을 활동 시각으로 사용함.
   *
   * @param event {@code INPUT}, {@code CLICK}, {@code NAVIGATION} 중 하나
   */
  public record Activity(String event) {}
}
