package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.EditLockRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.DraftService;
import com.tripee.backend.service.admin.EditLockService;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

/** PostgreSQL 통계로 초안 반복 저장 시 출처 수에 따라 조회와 삽입 횟수가 늘어나는지 검증함. */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfSystemProperty(named = "tripee.testcontainers", matches = "true")
class DraftSaveQueriesPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired SourceRepository sources;
  @Autowired DraftService drafts;
  @Autowired EditLockService locks;
  @Autowired EditLockRepository rows;
  @Autowired TransactionTemplate transactions;
  @Autowired JdbcClient jdbc;
  @Autowired ObjectMapper json;

  private final MockHttpSession session = new MockHttpSession();
  private long city;
  private String token, version;
  private ObjectNode input;

  /**
   * 일반 콘텐츠나 안전정보에 지정한 수의 출처를 등록하고 이후 저장에서는 최초 확인 기록을 유지하도록 설정함.
   *
   * @param safety 참이면 안전정보에, 거짓이면 대표 경험에 출처를 연결함
   * @param size 한 항목에 연결할 출처 문서 수
   */
  private void prepare(boolean safety, int size) {
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", Instant.now()));
    city = cities.create(1, 1, null, null, null, null, null).cityId();
    token = locks.acquire(city, 1, UUID.randomUUID(), session).leaseToken();
    version = drafts.find(city, 1, token, session).version();
    input = (ObjectNode) json.readTree("""
        {"nameKo":"교토","nameEn":"Kyoto","coordinates":{"latitude":35,"longitude":135},
         "tagline":null,"tagIds":[],"photos":[],"contentItems":[],"safetyDraft":null}
        """);
    ObjectNode item = (ObjectNode) json.readTree(safety ? """
        {"kind":"LOCAL_CAUTION","assessment":"CAUTION","officialLevel":null,
         "scopeType":"CITY","originalScopeText":"교토","cityCoverage":"WHOLE_CITY",
         "cityScopeNote":"전역","title":"제목","body":"본문","displayOrder":1,
         "effectiveFrom":null,"effectiveUntil":null}
        """ : """
        {"id":null,"kind":"EXPERIENCE","title":"제목","body":"본문","displayOrder":1,"isSelected":true}
        """);
    ArrayNode links = item.putArray("sources");
    for (int i = 0; i < size; i++) {
      String id = sources.create("https://example.org/" + city + "/" + i, "자료", null).id();
      links.addObject().put("sourceDocumentId", id).put("evidenceNote", "근거").put("reviewAction", "CONFIRM");
    }
    if (safety) input.putObject("safetyDraft").put("reviewState", "PARTIAL").putArray("items").add(item);
    else input.putArray("contentItems").add(item);
    JsonNode first = save();
    if (!safety) item.set("id", first.at("/contentItems/0/id"));
    for (JsonNode link : links) ((ObjectNode) link).put("reviewAction", "KEEP");
  }

  /**
   * 초안을 저장한 뒤 다음 요청이 최신 버전을 사용하도록 ETag를 갱신하고 저장 결과를 반환함.
   *
   * @return 최신 ETag에 해당하는 저장 직후의 초안 본문
   */
  private tools.jackson.databind.JsonNode save() {
    Versioned<JsonNode> savedDraft = drafts.replace(city, 1, token, version, input, session);
    version = savedDraft.version();
    return savedDraft.value();
  }

  // 격리 컨테이너의 앱 계정이 실행한 최상위 SQL만 세며 통계 조회 자체는 제외한다.
  /**
   * 반복 저장 전후의 누적 실행 횟수를 비교해 출처 수에 따른 쿼리 증가 여부를 판별함.
   *
   * @param calls 집계 대상 SQL의 총 실행 횟수
   * @param reads SELECT 실행 횟수
   * @param sourceReads 출처 문서 및 안전 근거 조회 횟수
   * @param sourceWrites 일반 콘텐츠 또는 안전정보의 출처 연결 삽입 횟수
   */
  private record Totals(long calls, long reads, long sourceReads, long sourceWrites) {}
  /**
   * PostgreSQL 실행 통계에서 앱 계정의 전체 SQL과 출처 관련 조회 및 삽입 횟수를 따로 집계함.
   *
   * @return 현재 연결 계정의 누적 실행 통계
   */
  private Totals totals() {
    return jdbc.sql("""
        SELECT coalesce(sum(calls),0), coalesce(sum(calls) FILTER (WHERE query ILIKE 'SELECT%'),0),
               coalesce(sum(calls) FILTER (WHERE query ILIKE 'SELECT%FROM source_document%'
                 OR query ILIKE 'SELECT%FROM safety_item %JOIN safety_source %'),0),
               coalesce(sum(calls) FILTER (WHERE query ILIKE 'INSERT INTO content_source%'
                 OR query ILIKE 'INSERT INTO safety_source%'),0)
        FROM public.pg_stat_statements
        WHERE userid=current_user::regrole AND toplevel AND query NOT ILIKE '%pg_stat_statements%'
          AND query ~* '^(SELECT|INSERT|UPDATE|DELETE|SET CONSTRAINTS)'
        """).query((rs, n) -> new Totals(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4))).single();
  }

  /**
   * 출처가 1개에서 100개로 늘어도 확인 기록이 보존되고 저장당 출처 조회와 삽입 횟수가 일정한지 확인함.
   *
   * @param safety 안전정보와 일반 콘텐츠 중 출처를 연결해 측정할 대상
   * @param size 비교할 출처 수로 1개, 10개 또는 100개임
   */
  @ParameterizedTest
  @CsvSource({"false,1", "false,10", "false,100", "true,1", "true,10", "true,100"})
  void measuresRepeatedDraftSave(boolean safety, int size) throws Exception {
    boolean profile = Boolean.getBoolean("tripee.draftProfile");
    prepare(safety, size);
    String pointer = safety ? "/safetyDraft/items/0/sources" : "/contentItems/0/sources";
    JsonNode original = save().at(pointer);
    assertThat(original.size()).isEqualTo(size);
    assertThat(original.get(0).get("checkedAt").isNull()).isFalse();
    if (profile) for (int i = 0; i < 4; i++) save();
    long[] durations = new long[profile ? 20 : 1];
    Totals before = totals();
    for (int i = 0; i < durations.length; i++) {
      long start = System.nanoTime();
      JsonNode savedDraftData = save();
      durations[i] = System.nanoTime() - start;
      assertThat(savedDraftData.at(pointer)).isEqualTo(original);
    }
    Totals after = totals();
    Arrays.sort(durations);
    double calls = (after.calls - before.calls) / (double) durations.length;
    double reads = (after.reads - before.reads) / (double) durations.length;
    if (profile) {
      double[] waits = new double[5];
      for (int i = 0; i < waits.length; i++) waits[i] = concurrentWait();
      Arrays.sort(waits);
      System.out.printf(Locale.ROOT, "DRAFT-PROFILE %s %d SQL=%.1f reads=%.1f median=%.2f p95=%.2f wait=%.2f ms%n",
          safety ? "safety" : "content", size, calls, reads,
          (durations[9] + durations[10]) / 2e6, durations[18] / 1e6, waits[2]);
    }
    locks.releaseSession(session);
    // 전체 통계에는 트리거 등도 포함되므로 출처의 조회·삽입 횟수를 별도로 검증한다.
    assertThat(after.sourceReads - before.sourceReads).isEqualTo((safety ? 2L : 1L) * durations.length);
    assertThat(after.sourceWrites - before.sourceWrites).isEqualTo(durations.length);
  }

  // 같은 도시에서 두 번째 연결이 잠금을 대기 중임을 확인한 뒤 저장한다.
  // 커밋 직전 PostgreSQL이 기록한 대기 시작 시각을 기준으로 경과 시간을 측정한다.
  /**
   * 같은 도시의 저장과 경합하는 연결의 대기 시간을 측정함.
   *
   * @return 두 번째 연결이 잠금을 기다린 시간의 밀리초 값
   */
  private double concurrentWait() throws Exception {
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      WaitResult result = transactions.execute(status -> {
        rows.lockCity(city);
        Future<?> contender = pool.submit(() -> rows.lockCity(city));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (waitMillis() == null) {
          if (System.nanoTime() > deadline) throw new AssertionError("대기 연결을 확인할 수 없습니다.");
          java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
        }
        save();
        return new WaitResult(contender, waitMillis());
      });
      result.contender().get(5, TimeUnit.SECONDS);
      return result.millis();
    }
  }

  /**
   * 잠금을 기다리는 작업과 커밋 직전 측정한 대기 시간을 함께 보관함.
   *
   * @param contender 커밋 후 종료를 확인할 두 번째 연결의 비동기 작업
   * @param millis 첫 연결이 잠금을 보유한 동안 측정한 대기 시간(밀리초)
   */
  private record WaitResult(java.util.concurrent.Future<?> contender, double millis) {}

  /**
   * 현재 DB 연결 때문에 잠금을 기다리는 요청이 있으면 대기 시간을 밀리초로 반환함.
   *
   * @return 잠금 대기 시간(밀리초)으로, 현재 연결을 기다리는 요청이 없으면 {@code null}
   */
  private Double waitMillis() {
    return jdbc.sql("""
        SELECT extract(epoch FROM clock_timestamp() - waitstart) * 1000 FROM pg_locks
        WHERE NOT granted AND waitstart IS NOT NULL AND pg_backend_pid() = ANY(pg_blocking_pids(pid))
        """).query(Double.class).optional().orElse(null);
  }
}
