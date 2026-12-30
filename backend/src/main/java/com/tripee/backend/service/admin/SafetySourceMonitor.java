package com.tripee.backend.service.admin;

import com.tripee.backend.repository.admin.SafetySourceCheckRepository;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import javax.net.ssl.HttpsURLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 설정된 HTTPS 원문을 주기적으로 점검해 안전정보 출처의 변경 여부를 추적할 수 있도록 함. */
@Service
@Profile("postgres")
@EnableScheduling
public class SafetySourceMonitor {
  private static final Logger log = LoggerFactory.getLogger(SafetySourceMonitor.class);
  /** 원문을 메모리로 읽을 때 적용하는 크기 상한임. 초과 여부는 한 바이트를 더 읽어 판별함. */
  private static final int MAX_BYTES = 4 * 1024 * 1024;
  private final SafetySourceCheckRepository checks;
  private final Clock clock;
  private final List<URI> urls;

  /**
   * 예약 점검에 사용할 주소 목록의 중복을 제거하고 허용된 HTTPS 형식인지 확인함.
   *
   * @param checks 점검 대상을 선점하고 결과를 저장하는 저장소
   * @param clock 중복 점검을 피하기 위한 회차 계산 시계
   * @param configured 쉼표로 구분한 원문 주소 목록, 비어 있으면 외부 요청을 보내지 않음
   * @throws IllegalArgumentException 올바른 HTTPS 주소가 아니거나 인증 정보 또는 프래그먼트를 포함한 경우
   */
  public SafetySourceMonitor(SafetySourceCheckRepository checks, Clock clock,
      @Value("${tripee.safety.monitor-urls:}") String configured) {
    this.checks = checks;
    this.clock = clock;
    urls = Arrays.stream(configured.split(",")).map(String::strip).filter(s -> !s.isEmpty())
        .map(URI::create).distinct().toList();
    for (URI uri : urls) {
      if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
          || uri.getUserInfo() != null || uri.getFragment() != null) {
        throw new IllegalArgumentException("원문 점검 목록에는 인증 정보나 프래그먼트가 없는 HTTPS URL을 입력해 주세요.");
      }
    }
  }

  /** 한국 시각 오전과 오후 9시에 점검 대상을 선점하고 원문을 읽지 못한 경우에도 결과를 기록함. */
  @Scheduled(cron = "0 0 9,21 * * *", zone = "Asia/Seoul")
  public void checkSources() {
    OffsetDateTime slot = slotAt(clock.instant());
    for (URI uri : urls) {
      try {
        List<Long> documents = checks.claim(uri.toString(), slot);
        if (documents.isEmpty()) continue;
        // 원문을 가져오지 못하면 해시를 비워 이전 비교 기준을 보존하고 점검 실패를 기록함.
        String digest = null;
        try {
          digest = fetchDigest(uri);
        } catch (IOException error) {
          log.warn("안전 원문 확인 실패 ({})", uri.getHost());
        }
        checks.record(documents, slot, digest);
      } catch (RuntimeException failure) {
        log.error("안전 원문 점검 기록 실패 ({})", uri.getHost(), failure);
      }
    }
  }

  /**
   * 같은 점검 회차를 식별하도록 현재 시각을 UTC 기준 12시간 구간의 시작 시각으로 내림.
   *
   * @param now 원문 점검을 시작한 시각
   * @return 점검 회차를 식별할 UTC 기준 당일 0시 또는 12시
   */
  static OffsetDateTime slotAt(Instant now) {
    long seconds = 12 * 60 * 60;
    return Instant.ofEpochSecond(Math.floorDiv(now.getEpochSecond(), seconds) * seconds).atOffset(ZoneOffset.UTC);
  }

  /**
   * 자동 리디렉션을 끄고 설정된 주소에서 직접 받은 HTTP 200 응답의 본문만 비교에 사용함.
   *
   * @param uri 설정에서 허용한 HTTPS 원문 주소
   * @return 본문 변경 여부를 대조할 해시 문자열
   * @throws IOException 연결·응답 상태·본문 크기 검증이 실패한 경우
   */
  private String fetchDigest(URI uri) throws IOException {
    HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
    connection.setConnectTimeout(5000);
    connection.setReadTimeout(15000);
    connection.setInstanceFollowRedirects(false);
    try {
      int code = connection.getResponseCode();
      if (code != 200) throw new IOException("HTTP " + code);
      try (InputStream body = connection.getInputStream()) {
        return digest(body);
      }
    } finally {
      connection.disconnect();
    }
  }

  /**
   * 빈 본문과 크기 제한을 넘은 본문을 제외하고 원문 비교용 SHA-256 해시를 구함.
   *
   * @param body 호출자가 닫아야 하는 원문 응답 스트림
   * @return 원문 바이트에 대한 SHA-256 해시의 16진수 문자열
   * @throws IOException 읽기에 실패하거나 본문이 비어 있거나 4 MiB를 초과한 경우
   */
  static String digest(InputStream body) throws IOException {
    byte[] bytes = body.readNBytes(MAX_BYTES + 1);
    if (bytes.length == 0 || bytes.length > MAX_BYTES) throw new IOException("원문 크기 범위 초과");
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }
}
