package com.tripee.backend.controller.admin;

import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.PhotoFileService;
import com.tripee.backend.common.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** 공개 화면과 관리자 미리보기에서 사용하는 크기별 사진을 제공함. */
@RestController
@Profile("postgres")
public class PhotoFileController {
  private final PhotoFileService photos;
  private final Clock clock;

  public PhotoFileController(PhotoFileService photos, Clock clock) {
    this.photos = photos;
    this.clock = clock;
  }

  /** 기본 크기로 가공된 사진을 요청함. */
  @GetMapping("/api/v1/media/photo-assets/{assetId}")
  public ResponseEntity<byte[]> image(@PathVariable String assetId, HttpServletRequest request) {
    return image(assetId, request, false);
  }

  /** 확대 보기에 사용할 큰 이미지를 요청함. */
  @GetMapping("/api/v1/media/photo-assets/{assetId}/large")
  public ResponseEntity<byte[]> large(@PathVariable String assetId, HttpServletRequest request) {
    return image(assetId, request, true);
  }

  /** 유효한 관리자 세션과 인증 주체가 일치할 때만 관리자 조회 권한과 저장 금지 정책을 적용함. */
  private ResponseEntity<byte[]> image(String assetId, HttpServletRequest request, boolean large) {
    long id;
    try {
      if (!assetId.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
      id = Long.parseLong(assetId);
    } catch (NumberFormatException invalid) {
      throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "사진 ID를 확인해 주세요.");
    }
    HttpSession session = request.getSession(false);
    boolean admin = false;
    if (session != null && session.getAttribute(AdminSession.ATTRIBUTE) instanceof AdminSession state
        && !state.expired(clock.instant())
        && session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) instanceof SecurityContext context
        && context.getAuthentication() != null && context.getAuthentication().isAuthenticated()) {
      admin = context.getAuthentication().getName().equals(state.view(clock.instant(), false).admin().id());
    }
    PhotoFileService.Image image = photos.read(id, admin, large);
    return ResponseEntity.ok().header("Cache-Control", admin ? "private, no-store" : "private, no-cache")
        .contentType(image.mediaType()).body(image.bytes());
  }
}
