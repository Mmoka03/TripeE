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

@Tag("service")
class SafetySourceMonitorTest {
  @Test
  void twoSlotsMatchNineAmAndNinePmInKorea() {
    Instant before = Instant.parse("2026-12-04T11:59:59Z");
    assertThat(SafetySourceMonitor.slotAt(before).toInstant()).isEqualTo(Instant.parse("2026-12-04T00:00:00Z"));
    assertThat(SafetySourceMonitor.slotAt(before.plusSeconds(1)).toInstant()).isEqualTo(before.plusSeconds(1));
  }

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
