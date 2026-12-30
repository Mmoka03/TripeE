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

  /**
   * 이미지 조회 시 로그인 상태와 세션 만료를 함께 확인하도록 구성함.
   *
   * @param photos 공개 범위와 요청 크기에 맞는 가공 이미지를 조회하는 서비스
   * @param clock 관리자 세션 만료를 판정할 시계
   */
  public PhotoFileController(PhotoFileService photos, Clock clock) {
    this.photos = photos;
    this.clock = clock;
  }

  /**
   * 도시 상세 패널에 쓸 가공 사진을 제공함.
   * 익명 요청은 현재 공개 도시의 게시본에 연결된 검수 완료 사진만 허용함. 차단된 사진은 404로 처리함.
   *
   * @param assetId 이미지 URL에 포함된 사진 자산 ID
   * @param request 관리자 조회 여부를 판정할 기존 세션과 인증 정보를 담은 요청
   * @return 패널용 이미지 바이트와 실제 미디어 유형, 요청자에 따른 캐시 정책
   * @see "docs/backend/openapi-v1.json · getPhotoImage"
   */
  @GetMapping("/api/v1/media/photo-assets/{assetId}")
  public ResponseEntity<byte[]> image(@PathVariable String assetId, HttpServletRequest request) {
    return image(assetId, request, false);
  }

  /**
   * 사용자가 사진을 확대할 때 패널과 같은 공개 조건으로 큰 이미지를 제공함.
   * 확대용 파일이 등록되지 않은 기존 사진은 기본 크기의 가공 사진으로 대체하며 비공개 원본은 노출하지 않음.
   *
   * @param assetId 이미지 URL에 포함된 사진 자산 ID
   * @param request 관리자 조회 여부를 판정할 기존 세션과 인증 정보를 담은 요청
   * @return 확대용 이미지 또는 대체용 기본 이미지와 미디어 유형 및 캐시 정책
   * @see "docs/backend/openapi-v1.json · getLargePhotoImage"
   */
  @GetMapping("/api/v1/media/photo-assets/{assetId}/large")
  public ResponseEntity<byte[]> large(@PathVariable String assetId, HttpServletRequest request) {
    return image(assetId, request, true);
  }

  /**
   * 유효한 관리자 세션과 인증 주체가 일치할 때만 관리자 조회 권한과 저장 금지 정책을 적용함.
   *
   * @param assetId 이미지 URL에 포함된 사진 자산 ID
   * @param request 관리자 조회 여부를 판정할 기존 세션과 인증 정보를 담은 요청
   * @param large 참이면 확대용 파일을 우선 조회하고 거짓이면 패널용 파일을 조회
   * @return 권한에 맞는 이미지와 재사용 조건을 담은 응답
   * @throws ApiException 사진 ID가 잘못됐거나 요청자가 조회할 수 있는 파일이 없는 경우
   */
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
    // 관리자 필터가 적용되지 않는 미디어 경로이므로 세션의 만료 여부와 인증 주체 일치를 여기서 함께 검사함.
    if (session != null && session.getAttribute(AdminSession.ATTRIBUTE) instanceof AdminSession state
        && !state.expired(clock.instant())
        && session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY) instanceof SecurityContext context
        && context.getAuthentication() != null && context.getAuthentication().isAuthenticated()) {
      admin = context.getAuthentication().getName().equals(state.view(clock.instant(), false).admin().id());
    }
    PhotoFileService.Image image = photos.read(id, admin, large);
    // 공개 차단이 늦게 반영되지 않도록 익명 캐시는 재검증을 요구하고 관리자 미리보기는 저장을 금지함.
    return ResponseEntity.ok().header("Cache-Control", admin ? "private, no-store" : "private, no-cache")
        .contentType(image.mediaType()).body(image.bytes());
  }
}
