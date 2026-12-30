package com.tripee.backend.admin;

import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.controller.admin.PhotoFileController;
import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.PhotoFileService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 미디어 조회 시 사진 ID 검증과 관리자 세션 판정이 파일 접근 권한에 반영되는지 확인함. */
@Tag("controller")
class PhotoFileControllerTest {
  private final PhotoFileService photos = mock(PhotoFileService.class);
  private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
  private final PhotoFileController controller = new PhotoFileController(photos, Clock.fixed(now, ZoneOffset.UTC));

  /** 양의 정수 형식이 아니거나 범위를 넘는 사진 ID는 저장소 조회 전에 거절되는지 확인함. */
  @Test
  void rejectsMalformedAndOverflowingIdsBeforeAccessingStorage() {
    for (String id : List.of("0", "01", "-1", "9223372036854775808")) {
      assertThatThrownBy(() -> controller.image(id, new MockHttpServletRequest()))
          .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MALFORMED_REQUEST"));
    }
    verifyNoInteractions(photos);
  }

  /** 인증된 계정과 만료되지 않은 관리자 세션의 ID가 일치할 때만 관리자 권한으로 사진을 읽는지 확인함. */
  @Test
  void treatsOnlyMatchingUnexpiredAuthenticatedSessionAsAdministrator() {
    when(photos.read(anyLong(), anyBoolean(), anyBoolean())).thenReturn(new PhotoFileService.Image(new byte[]{1}, MediaType.IMAGE_PNG));
    MockHttpServletRequest request = new MockHttpServletRequest();
    controller.image("1", request);
    verify(photos).read(1, false, false);
    MockHttpSession session = new MockHttpSession();
    request.setSession(session);
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now));
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("8", null, List.of()));
    session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
    controller.image("2", request);
    verify(photos).read(2, false, false);
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("7", null, List.of()));
    assertThat(controller.image("3", request).getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
    verify(photos).read(3, true, false);
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("7", "A", now.minusSeconds(3600)));
    controller.image("4", request);
    verify(photos).read(4, false, false);
  }
}
