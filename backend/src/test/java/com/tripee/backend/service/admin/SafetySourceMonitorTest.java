package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.SafetySourceCheckRepository;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 안전정보 출처 점검의 실행 시각, 대상 선별과 원문 응답의 유효성을 검증함. */
@Tag("service")
class SafetySourceMonitorTest {
  /** 한국 시각 오후 9시 직전까지는 오전 9시 회차를 사용하고 정각에 새 회차로 전환하는지 확인함. */
  @Test
  void twoSlotsMatchNineAmAndNinePmInKorea() {
    Instant before = Instant.parse("2026-12-04T11:59:59Z");
    assertThat(SafetySourceMonitor.slotAt(before).toInstant()).isEqualTo(Instant.parse("2026-12-04T00:00:00Z"));
    assertThat(SafetySourceMonitor.slotAt(before.plusSeconds(1)).toInstant()).isEqualTo(before.plusSeconds(1));
  }

  /** 설정이 비면 점검을 생략하고 중복 URL에 연결된 문서가 없으면 한 번만 조회한 뒤 결과 기록을 생략하는지 확인함. */
  @Test
  void emptyConfigurationAndUnlinkedUrlsDoNotFetchOrRecord() {
    SafetySourceCheckRepository checks = mock(SafetySourceCheckRepository.class);
    Clock clock = Clock.systemUTC();
    new SafetySourceMonitor(checks, clock, "").checkSources();
    verifyNoInteractions(checks);
    String uri = "https://example.invalid/notice";
    when(checks.claim(eq(uri), any())).thenReturn(List.of());
    new SafetySourceMonitor(checks, clock, uri + "," + uri).checkSources();
    verify(checks).claim(eq(uri), any());
    verifyNoMoreInteractions(checks);
  }

  /** 원문 바이트로 계산한 해시를 대조하고 빈 응답과 4 MiB를 초과하는 응답을 거절하는지 확인함. */
  @Test
  void digestComparesTheActualBodyAndRejectsEmptyOrOversizedResponses() throws IOException {
    var abc = new ByteArrayInputStream(new byte[]{97,98,99});
    assertThat(SafetySourceMonitor.digest(abc)).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    for (int bytes : new int[]{0, 4 * 1024 * 1024 + 1}) {
      assertThatThrownBy(() -> SafetySourceMonitor.digest(new ByteArrayInputStream(new byte[bytes])))
          .isInstanceOf(IOException.class);
    }
  }
}
