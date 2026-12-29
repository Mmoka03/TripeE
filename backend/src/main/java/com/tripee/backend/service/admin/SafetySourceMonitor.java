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

@Service
@Profile("postgres")
@EnableScheduling
public class SafetySourceMonitor {
  private static final Logger log = LoggerFactory.getLogger(SafetySourceMonitor.class);
  private static final int MAX_BYTES = 4 * 1024 * 1024;
  private final SafetySourceCheckRepository checks;
  private final Clock clock;
  private final List<URI> urls;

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

  @Scheduled(cron = "0 0 9,21 * * *", zone = "Asia/Seoul")
  public void checkSources() {
    OffsetDateTime slot = slotAt(clock.instant());
    for (URI uri : urls) {
      try {
        List<Long> documents = checks.claim(uri.toString(), slot);
        if (documents.isEmpty()) continue;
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

  static OffsetDateTime slotAt(Instant now) {
    long seconds = 12 * 60 * 60;
    return Instant.ofEpochSecond(Math.floorDiv(now.getEpochSecond(), seconds) * seconds).atOffset(ZoneOffset.UTC);
  }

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
