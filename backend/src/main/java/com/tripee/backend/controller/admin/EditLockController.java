package com.tripee.backend.controller.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.CityId;
import com.tripee.backend.service.admin.EditLockService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 도시별 편집권의 획득, 갱신, 다른 창에서의 재개와 반납을 처리함. */
@RestController
@Profile("postgres")
public class EditLockController {
  private final EditLockService locks;

  /**
   * 편집 창의 획득·갱신·반납 요청을 같은 편집권 관리 서비스에 연결함.
   *
   * @param locks 도시별 편집권과 로그인 세션의 연결을 관리하는 서비스
   */
  public EditLockController(EditLockService locks) {
    this.locks = locks;
  }

  /**
   * 편집을 시작하거나 새로고침한 뒤 본인 작업을 재개할 수 있는지 판단하도록 잠금 상태와 소유자를 조회함.
   * 만료된 편집권은 잠금이 없는 상태로 표시하며 토큰을 노출하거나 유효 시간을 연장하지 않음.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @return 잠금 여부와 서버 시각. 유효한 잠금이 있으면 소유자, 편집 창 ID와 만료 시각도 포함
   * @see "docs/backend/openapi-v1.json · getEditLock"
   */
  @GetMapping("/api/v1/admin/cities/{cityId}/edit-lock")
  public EditLockService.View view(@PathVariable String cityId) {
    return locks.view(CityId.parse(cityId));
  }

  /**
   * 여러 창이 같은 도시 초안을 덮어쓰지 않도록 로그인 세션과 편집 창에 편집권을 발급함.
   * 유효한 잠금이 있으면 같은 관리자의 다른 창도 409를 받음. 획득한 토큰은 {@code X-Edit-Lock-Token} 헤더로 보냄.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param input 새로 편집을 시작할 창의 UUID
   * @param auth 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 새 편집권과 연결할 로그인 세션을 가진 요청
   * @return 201 응답. 편집 토큰, 갱신 주기, 만료 시각과 잠금 조회 경로
   * @see "docs/backend/openapi-v1.json · acquireEditLock"
   */
  @PostMapping("/api/v1/admin/cities/{cityId}/edit-lock")
  public ResponseEntity<EditLockService.Lease> acquire(@PathVariable String cityId, @RequestBody Acquire input,
                                                       Authentication auth, HttpServletRequest request) {
    long city = CityId.parse(cityId);
    if (input.editorInstanceId() == null) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "편집 창 ID를 확인해 주세요.");
    }
    EditLockService.Lease lease = locks.acquire(
        city, Long.parseLong(auth.getName()), input.editorInstanceId(), request.getSession(false));
    return ResponseEntity.created(URI.create("/api/v1/admin/cities/" + city + "/edit-lock")).body(lease);
  }

  /**
   * 편집 창이 열려 있는 동안 1분 간격으로 연결을 확인해 유효한 편집권의 만료 시각을 갱신함.
   * 로그인 유휴 시간은 연장하지 않으며 이미 만료된 편집권은 새로 획득해야 함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param auth 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 갱신된 편집권 만료 시각과 갱신 시점의 서버 시각
   * @see "docs/backend/openapi-v1.json · renewEditLock"
   */
  @PostMapping("/api/v1/admin/cities/{cityId}/edit-lock/heartbeats")
  public EditLockService.Heartbeat heartbeat(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, Authentication auth, HttpServletRequest request) {
    return locks.heartbeat(CityId.parse(cityId), Long.parseLong(auth.getName()), token, request.getSession(false));
  }

  /**
   * 새로고침 등으로 토큰을 잃은 관리자가 같은 로그인 세션에서 본인의 편집을 이어갈 때 사용함.
   * 확인한 기존 창 ID가 일치하면 새 창에 토큰을 발급해 이전 토큰을 무효화함. 미저장 입력은 복원되지 않음.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param input 확인한 기존 창과 작업을 이어받을 새 창의 UUID
   * @param auth 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @return 이전 토큰을 대체할 새 편집 토큰과 만료 정보
   * @see "docs/backend/openapi-v1.json · resumeEditLock"
   */
  @PostMapping("/api/v1/admin/cities/{cityId}/edit-lock/resumptions")
  public EditLockService.Lease resume(@PathVariable String cityId, @RequestBody Resume input,
      Authentication auth, HttpServletRequest request) {
    // 조회한 창과 새 창을 모두 받아야 확인하는 사이 다른 창에서 먼저 재개한 경우를 구분할 수 있음.
    if (input.expectedEditorInstanceId() == null || input.editorInstanceId() == null) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "편집 창 ID를 확인해 주세요.");
    }
    return locks.resume(CityId.parse(cityId), Long.parseLong(auth.getName()), input.expectedEditorInstanceId(),
        input.editorInstanceId(), request.getSession(false));
  }

  /**
   * 편집을 마칠 때 다른 관리자가 도시를 열 수 있도록 현재 창의 편집권을 반납함.
   * 변경을 저장하고 종료하려면 초안 저장이 성공한 뒤 반납해야 함. 반납 요청은 입력 내용을 저장하지 않음.
   * 성공하면 본문 없이 HTTP 204를 반환함.
   *
   * @param cityId 경로로 전달한 대상 도시 ID(양의 정수 문자열)
   * @param token 현재 편집 창에 발급된 {@code X-Edit-Lock-Token} 헤더 값
   * @param auth 작업자 ID를 제공하는 관리자 인증 정보
   * @param request 편집권을 발급받은 로그인 세션을 확인할 요청
   * @see "docs/backend/openapi-v1.json · releaseEditLock"
   */
  @DeleteMapping("/api/v1/admin/cities/{cityId}/edit-lock")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void release(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
                      Authentication auth, HttpServletRequest request) {
    locks.release(CityId.parse(cityId), Long.parseLong(auth.getName()), token, request.getSession(false));
  }

  /**
   * 도시 편집을 시작한 창을 식별함.
   *
   * @param editorInstanceId 동일한 계정으로 열린 다른 창과 구분할 새 편집 창 UUID
   */
  public record Acquire(UUID editorInstanceId) {}
  /**
   * 재개를 확인하는 사이 다른 창이 먼저 편집권을 가져갔는지 비교하는 요청임.
   *
   * @param expectedEditorInstanceId 잠금 상태를 조회해 확인한 원래 창 UUID
   * @param editorInstanceId 기존 창과 다른 새 편집 창 UUID
   */
  public record Resume(UUID expectedEditorInstanceId, UUID editorInstanceId) {}
}
