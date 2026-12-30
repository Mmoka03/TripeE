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

  public EditLockController(EditLockService locks) {
    this.locks = locks;
  }

  /** 편집을 시작하기 전에 현재 잠금 상태와 소유자 정보를 조회함. */
  @GetMapping("/api/v1/admin/cities/{cityId}/edit-lock")
  public EditLockService.View view(@PathVariable String cityId) {
    return locks.view(CityId.parse(cityId));
  }

  /** 편집 창 ID가 있는 요청에 대해 로그인한 관리자의 편집권 발급을 요청함. */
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

  /** 현재 세션과 편집 토큰으로 편집권의 유효 시간을 연장함. */
  @PostMapping("/api/v1/admin/cities/{cityId}/edit-lock/heartbeats")
  public EditLockService.Heartbeat heartbeat(@PathVariable String cityId,
      @RequestHeader("X-Edit-Lock-Token") String token, Authentication auth, HttpServletRequest request) {
    return locks.heartbeat(CityId.parse(cityId), Long.parseLong(auth.getName()), token, request.getSession(false));
  }

  /** 기존 창과 새 창의 ID를 모두 전달해 확인한 편집권만 새 창에서 재개함. */
  @PostMapping("/api/v1/admin/cities/{cityId}/edit-lock/resumptions")
  public EditLockService.Lease resume(@PathVariable String cityId, @RequestBody Resume input,
      Authentication auth, HttpServletRequest request) {
    if (input.expectedEditorInstanceId() == null || input.editorInstanceId() == null) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "편집 창 ID를 확인해 주세요.");
    }
    return locks.resume(CityId.parse(cityId), Long.parseLong(auth.getName()), input.expectedEditorInstanceId(),
        input.editorInstanceId(), request.getSession(false));
  }

  /** 요청한 관리자와 세션에 속하는 편집권을 반납함. */
  @DeleteMapping("/api/v1/admin/cities/{cityId}/edit-lock")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void release(@PathVariable String cityId, @RequestHeader("X-Edit-Lock-Token") String token,
                      Authentication auth, HttpServletRequest request) {
    locks.release(CityId.parse(cityId), Long.parseLong(auth.getName()), token, request.getSession(false));
  }

  public record Acquire(UUID editorInstanceId) {}
  public record Resume(UUID expectedEditorInstanceId, UUID editorInstanceId) {}
}
