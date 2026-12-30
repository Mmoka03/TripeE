package com.tripee.backend.admin;

import com.tripee.backend.PostgresIntegrationTestBase;
import com.tripee.backend.common.exception.ApiException;
import com.tripee.backend.model.admin.Versioned;
import com.tripee.backend.repository.admin.AdminCityRepository;
import com.tripee.backend.repository.admin.DraftRepository;
import com.tripee.backend.repository.admin.SourceRepository;
import com.tripee.backend.service.admin.AdminSession;
import com.tripee.backend.service.admin.SafetyService;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 안전정보를 다시 게시할 때 기존 출처 검토를 유지할 수 있는 조건을 PostgreSQL에서 검증함. */
@Tag("postgres")
@Tag("integration")
@ActiveProfiles("postgres")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "TRIPEE_TEST_ISOLATED_DB", matches = "true")
@Transactional
class SafetyReliabilityPostgresTest extends PostgresIntegrationTestBase {
  @Autowired AdminCityRepository cities;
  @Autowired DraftRepository drafts;
  @Autowired SourceRepository sources;
  @Autowired SafetyService safety;
  @Autowired ObjectMapper json;

  /**
   * 같은 출처와 근거를 두고 검토 상태만 변경할 수 있도록 일부 구역의 통제 안내를 구성함.
   *
   * @param id 원문 발췌와 확인 메모를 연결할 출처 문서 ID
   * @return 도시 일부에 적용되는 입구 통제 주의사항 본문
   */
  private ObjectNode input(String id) {
    return (ObjectNode) json.readTree("""
        {"reviewState":"PARTIAL","items":[{"kind":"LOCAL_CAUTION","assessment":"CAUTION",
         "officialLevel":null,"scopeType":"CITY","originalScopeText":"교토","cityCoverage":"PART_OF_CITY",
         "cityScopeNote":"동쪽 입구","title":"입구 통제","body":"통제 기간 확인 필요","displayOrder":1,
         "effectiveFrom":null,"effectiveUntil":null,"sources":[{"sourceDocumentId":"%s",
         "evidenceNote":"공지와 대조","evidenceExcerpt":"동쪽 입구 통제","reviewAction":"CONFIRM"}]}]}
        """.formatted(id));
  }

  /**
   * 검수자가 누구인지 확인할 수 있도록 관리자 정보가 담긴 세션을 준비함.
   *
   * @return 관리자 A의 현재 활동 시각이 설정된 모의 세션
   */
  private static MockHttpSession session() {
    var session = new MockHttpSession();
    session.setAttribute(AdminSession.ATTRIBUTE, new AdminSession("1", "A", Instant.now()));
    return session;
  }

  /** 미분류 출처의 기존 공지를 재확인 중으로 전환하면 원래 확인자와 출처 기록이 보존되는지 검증함. */
  @Test
  void existingUnclassifiedClaimCanBeFlaggedWithoutRefreshingItsReview() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    SourceRepository.Source source = sources.create("https://example.org/legacy", "기존 공지", null);
    ObjectNode request = input(source.id());
    drafts.createPublishedSafety(city, 2, null, request);
    Versioned<JsonNode> prior = safety.current(city);

    ((ObjectNode) request.at("/items/0")).put("reliabilityStatus", "RECHECKING");
    ((ObjectNode) request.at("/items/0/sources/0")).put("reviewAction", "KEEP");
    Versioned<JsonNode> current = safety.publish(city, 1, prior.version(), request, session());
    assertThat(current.value().at("/items/0/reliabilityStatus").asString()).isEqualTo("RECHECKING");
    assertThat(current.value().at("/items/0/sources")).isEqualTo(prior.value().at("/items/0/sources"));
    assertThat(current.value().at("/items/0/sources/0/checkedBy/id").asString()).isEqualTo("2");
    assertThat(current.value().at("/items/0/sources/0/sourceDocument/publisherType").asString()).isEqualTo("UNKNOWN");
  }

  /** 개인 제보를 채택한 예외 사유가 달라지면 기존 확인 기록을 그대로 재사용할 수 없는지 검증함. */
  @Test
  void changingInformalSourceExceptionCannotReuseItsEarlierReview() {
    long city = cities.create(1, 1, null, null, null, null, null).cityId();
    SourceRepository.Source source = sources.create("https://example.org/account/post", "개인 제보", null,
        "INDIVIDUAL", "SNS", null);
    ObjectNode request = input(source.id());
    ObjectNode item = (ObjectNode) request.at("/items/0");
    item.put("exceptionReason", "대리인과 통화하여 공지 발행자 확인");
    Versioned<JsonNode> before = safety.publish(city, 1, safety.current(city).version(), request, session());
    ((ObjectNode) item.at("/sources/0")).put("reviewAction", "KEEP");
    item.put("exceptionReason", "다른 검토 사유");
    assertThatThrownBy(() -> safety.publish(city, 1, before.version(), request, session()))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
  }
}
